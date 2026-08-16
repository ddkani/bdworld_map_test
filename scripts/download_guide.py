"""Naver 지도 Android SDK 공식 가이드(guide-ko) 로컬 미러링 스크립트.

사용법:
    .venv/bin/python scripts/download_guide.py [--force] [--extract] [--dest PATH]

핵심 설계: URL 경로(/android-map-sdk/X)를 로컬 경로(docs/sdk-guide/X)에 1:1로
보존한다. guide-ko/*.html 이 참조하는 ../assets/*.png, gitbook/** 상대링크가
리라이트 없이 로컬에서 그대로 열리는 것이 이 구조의 근거다.

--extract: 각 페이지의 GitBook 본문(section.normal)을 markdown으로 추출해
extracted/ 에 저장한다. 언어 탭(gbcg-codegroup)은 같은 코드를 Java/Kotlin
(또는 Groovy/Kotlin) 두 벌로 담고 있어 grep 시 중복이 생기므로, 이 프로젝트가
Java 전용인 점에 맞춰 Java(없으면 Groovy, 그마저 없으면 첫 번째) 탭만 남긴다.
"""

import argparse
import os
import re
import sys
import time
from collections import deque
from pathlib import Path
from urllib.parse import urljoin, urlsplit

import requests
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry

BASE = "https://navermaps.github.io/android-map-sdk/"

# 2026-08 시점 실측으로 검증된 전체 페이지 목록 (2.html 같은 챕터 상위 번호는 404).
# 사이드바 파싱이 이 시드를 보완하므로, 상류에 페이지가 추가돼도 자동으로 수습된다.
SEED_PAGES = [
    "index.html", "0.html", "1.html",
    "2-1.html", "2-2.html", "2-3.html", "2-4.html",
    "3-1.html", "3-2.html",
    "4-1.html", "4-2.html",
    "5-1.html", "5-2.html", "5-3.html", "5-4.html",
    "5-5.html", "5-6.html", "5-7.html", "5-8.html",
]

# HTML이 태그로 참조하지 않고 gitbook.js가 런타임에 로드하는 파일 — 파싱으로는 안 잡힌다.
EXTRA_FILES = ["guide-ko/search_index.json"]

REQUEST_TIMEOUT = 30
POLITE_DELAY = 0.2  # github.io 정적 서버지만 연속 요청 사이 최소한의 간격


def make_session() -> requests.Session:
    session = requests.Session()
    retry = Retry(total=3, backoff_factor=1, status_forcelist=(429, 500, 502, 503, 504))
    session.mount("https://", HTTPAdapter(max_retries=retry))
    session.headers["User-Agent"] = "map-test-guide-mirror/1.0 (offline analysis)"
    return session


def rel_of(url: str) -> str | None:
    """BASE 하위 URL을 로컬 상대경로로 변환. BASE 밖(외부 CDN 등)이면 None."""
    if not url.startswith(BASE):
        return None
    rel = urlsplit(url).path[len(urlsplit(BASE).path):]
    if rel.endswith("/") or rel == "":
        rel += "index.html"  # 디렉터리 URL(예: 사이드바 Home의 './')은 index.html로 서빙된다
    return rel


class Mirror:
    def __init__(self, dest: Path, force: bool):
        self.dest = dest
        self.force = force
        self.session = make_session()
        self.counts = {"ok": 0, "skip": 0, "fail": 0}
        self.failed_urls: list[str] = []

    def fetch(self, url: str) -> Path | None:
        """URL 1개를 로컬에 저장. 성공/skip 시 로컬 경로, 실패 시 None."""
        rel = rel_of(url)
        if rel is None:
            return None
        local = self.dest / rel
        if not self.force and local.exists() and local.stat().st_size > 0:
            self.counts["skip"] += 1
            return local
        local.parent.mkdir(parents=True, exist_ok=True)
        part = local.with_suffix(local.suffix + ".part")
        try:
            resp = self.session.get(url, timeout=REQUEST_TIMEOUT)
            resp.raise_for_status()
            part.write_bytes(resp.content)
            os.replace(part, local)  # 원자적 완성 — 중단돼도 잘린 파일이 남지 않는다
            self.counts["ok"] += 1
            time.sleep(POLITE_DELAY)
            return local
        except requests.RequestException as e:
            part.unlink(missing_ok=True)
            self.counts["fail"] += 1
            self.failed_urls.append(f"{url} ({e})")
            return None


def collect_refs(local_html: Path, page_url: str) -> tuple[set[str], set[str]]:
    """페이지 HTML에서 (같은 가이드의 페이지 URL들, BASE 하위 에셋 URL들)을 수집."""
    from bs4 import BeautifulSoup

    soup = BeautifulSoup(local_html.read_text(encoding="utf-8"), "html.parser")
    pages: set[str] = set()
    assets: set[str] = set()

    guide_dir = urljoin(page_url, ".")  # 페이지가 속한 디렉터리(guide-ko/)만 크롤 범위로 제한
    for a in soup.find_all("a", href=True):
        url = urljoin(page_url, a["href"]).split("#")[0]
        if url.startswith(guide_dir) and (url.endswith(".html") or url.endswith("/")):
            pages.add(urljoin(url, "index.html") if url.endswith("/") else url)

    for tag, attr in (("img", "src"), ("link", "href"), ("script", "src")):
        for el in soup.find_all(tag, **{attr: True}):
            url = urljoin(page_url, el[attr]).split("#")[0]
            if url.startswith(BASE) and not url.endswith((".html", "/")):
                assets.add(url)
    return pages, assets


def collect_css_urls(local_css: Path, css_url: str) -> set[str]:
    """CSS 안의 url(...) 참조(웹폰트 등) 수집. 쿼리스트링(?v=)은 저장 경로에서 제거된다."""
    text = local_css.read_text(encoding="utf-8", errors="replace")
    found: set[str] = set()
    for raw in re.findall(r"url\(\s*['\"]?([^'\")]+)['\"]?\s*\)", text):
        if raw.startswith("data:"):
            continue
        url = urljoin(css_url, raw).split("#")[0].split("?")[0]
        if url.startswith(BASE):
            found.add(url)
    return found


def run_mirror(dest: Path, force: bool) -> int:
    mirror = Mirror(dest, force)

    # 1) 페이지: 시드 + 사이드바에서 발견되는 미방문 페이지
    queue = deque(urljoin(BASE, f"guide-ko/{p}") for p in SEED_PAGES)
    visited: set[str] = set()
    page_fail = 0
    all_assets: set[str] = set()
    while queue:
        url = queue.popleft()
        if url in visited:
            continue
        visited.add(url)
        local = mirror.fetch(url)
        if local is None:
            page_fail += 1
            continue
        pages, assets = collect_refs(local, url)
        all_assets |= assets
        for p in pages:
            if p not in visited:
                queue.append(p)

    # 2) 에셋 + CSS 2차 패스(폰트류)
    css_targets: list[tuple[Path, str]] = []
    for url in sorted(all_assets):
        local = mirror.fetch(url)
        if local is not None and url.endswith(".css"):
            css_targets.append((local, url))
    for local_css, css_url in css_targets:
        for url in sorted(collect_css_urls(local_css, css_url)):
            mirror.fetch(url)

    # 3) 파싱으로 안 잡히는 명시 파일
    for rel in EXTRA_FILES:
        if mirror.fetch(urljoin(BASE, rel)) is None:
            page_fail += 1  # 검색 인덱스는 분석 자료의 일부라 페이지급으로 취급

    c = mirror.counts
    print(f"pages visited: {len(visited)} / downloaded+extra ok: {c['ok']}, "
          f"skip: {c['skip']}, fail: {c['fail']}")
    for line in mirror.failed_urls:
        print(f"  FAIL {line}", file=sys.stderr)
    return 1 if page_fail else 0


def dedupe_codegroups(section) -> None:
    """언어 탭 그룹을 대표 탭 하나로 치환한다. 우선순위: Java > Groovy > 첫 탭.

    (Java/Kotlin 예제 페이지는 Java를, Gradle 스니펫(Groovy/Kotlin DSL)은
    이 프로젝트 빌드 스크립트와 같은 Groovy를 남기는 효과)
    """
    for group in section.select("div.gbcg-codegroup"):
        items = group.select("div.gbcg-tab-item")
        if not items:
            continue
        keep = None
        for pref in ("gbcb-Java", "gbcb-Groovy"):
            keep = next((it for it in items if pref in it.get("class", [])), None)
            if keep is not None:
                break
        group.replace_with(keep if keep is not None else items[0])


def _fence_lang(el) -> str:
    """코드 fence 언어 결정. markdownify는 <pre>를 넘기지만
    highlight.js 언어 클래스(lang-Java 등)는 자식 <code>에 붙어 있다."""
    candidates = list(el.get("class") or [])
    code = el.find("code")
    if code is not None:
        candidates += code.get("class") or []
    return next((c[5:].lower() for c in candidates if c.startswith("lang-")), "")


def run_extract(dest: Path) -> int:
    from bs4 import BeautifulSoup
    from markdownify import markdownify

    guide_dir = dest / "guide-ko"
    out_dir = dest / "extracted"
    pages = sorted(guide_dir.glob("*.html"))
    if not pages:
        print(f"미러가 없습니다: {guide_dir} — 먼저 미러링을 실행하세요", file=sys.stderr)
        return 1
    out_dir.mkdir(parents=True, exist_ok=True)
    for page in pages:
        soup = BeautifulSoup(page.read_text(encoding="utf-8"), "html.parser")
        section = soup.select_one("section.normal")
        if section is None:
            continue
        dedupe_codegroups(section)
        title = soup.title.get_text(strip=True) if soup.title else page.stem
        md = markdownify(str(section), heading_style="ATX",
                         code_language_callback=_fence_lang)
        header = f"# {title}\n\n> 원본: {urljoin(BASE, 'guide-ko/' + page.name)}\n\n"
        (out_dir / f"{page.stem}.md").write_text(header + md.strip() + "\n", encoding="utf-8")
    print(f"extracted: {len(pages)} pages -> {out_dir}")
    return 0


def main() -> int:
    root = Path(__file__).resolve().parents[1]  # cwd 무관하게 프로젝트 루트 기준
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--force", action="store_true", help="존재하는 파일도 다시 받는다")
    parser.add_argument("--extract", action="store_true", help="미러에서 페이지별 markdown 추출")
    parser.add_argument("--dest", type=Path, default=root / "docs" / "sdk-guide")
    args = parser.parse_args()

    if args.extract:
        return run_extract(args.dest)
    return run_mirror(args.dest, args.force)


if __name__ == "__main__":
    sys.exit(main())
