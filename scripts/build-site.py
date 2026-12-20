#!/usr/bin/env python3
"""Render Plinket from Stowpot and published GitHub releases."""

import argparse
from datetime import datetime
from hashlib import sha256
from html import escape
import json
import os
from pathlib import Path
import shutil
import subprocess

from jinja2 import Environment, FileSystemLoader, StrictUndefined
from stowpot import Stowpot


ROOT = Path(__file__).resolve().parent.parent
RELEASES_START = "<!-- releases:start -->"
RELEASES_END = "<!-- releases:end -->"


def example_publication() -> dict:
    return json.loads((ROOT / "docs/site.json").read_text())


def load_publication(production: bool) -> dict:
    url = os.getenv("STOWPOT_URL")
    token = os.getenv("STOWPOT_READ_TOKEN")
    item_id = os.getenv("STOWPOT_PUBLICATION_ID")
    if not production and not any((url, token, item_id)):
        return example_publication()
    if not all((url, token, item_id)):
        raise ValueError("Set STOWPOT_URL, STOWPOT_READ_TOKEN and STOWPOT_PUBLICATION_ID")
    item = Stowpot(base_url=url, token=token).get_item(item_id)
    content = item["content"]
    if content["format"] != "json" or not isinstance(content["value"], dict):
        raise ValueError("Expected a JSON publication from Stowpot")
    return content["value"]


def load_snapshot() -> dict:
    snapshot = os.getenv("STOWPOT_PUBLICATION_JSON")
    if not snapshot:
        raise ValueError("Set STOWPOT_PUBLICATION_JSON to the approved Stowpot export")
    return json.loads(snapshot)


def seed_publication() -> str:
    client = Stowpot(base_url=os.environ["STOWPOT_URL"], token=os.environ["STOWPOT_WRITE_TOKEN"])
    item = {
        "title": "Plinket · plinket.4z.nu",
        "content": {"format": "json", "value": example_publication()},
    }
    digest = sha256(json.dumps(item, sort_keys=True).encode()).hexdigest()
    return client.create_item(item, idempotency_key=f"plinket-{digest}")["id"]


def required_text(value: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ValueError("Expected non-empty publication text")
    return value


def required_rows(value: list) -> list:
    if not isinstance(value, list) or not value:
        raise ValueError("Expected a non-empty publication list")
    return value


def feature_icon(name: str) -> str:
    if name not in ("album", "cassette", "headphones"):
        raise ValueError("Unknown Plinket feature icon")
    return f"{name}.svg"


def fetch_releases(repository: str) -> list[dict]:
    result = subprocess.run(
        [
            "gh", "api", f"repos/{repository}/releases?per_page=100",
            "--paginate", "--slurp",
            "-H", "Accept: application/vnd.github.html+json",
        ],
        check=True,
        stdout=subprocess.PIPE,
        text=True,
    )
    return [release for page in json.loads(result.stdout) for release in page]


def release_html(release: dict) -> str:
    version = escape(release["tag_name"])
    url = escape(release["html_url"], quote=True)
    published = datetime.fromisoformat(release["published_at"].replace("Z", "+00:00"))
    date = published.strftime("%B %d, %Y").replace(" 0", " ")
    # GitHub renders and sanitizes Markdown via the HTML media type requested above.
    notes = release["body_html"] or "<p>No release notes were provided.</p>"
    return f"""<article class="release">
            <h2>{version}</h2>
            <p class="updated"><time datetime="{published.date().isoformat()}">{date}</time> · <a href="{url}">View on GitHub</a></p>
            <div class="release-notes">{notes}</div>
        </article>"""


def render_changelog(template: str, releases: list[dict]) -> str:
    published = [release for release in releases if not release["draft"] and not release["prerelease"]]
    published.sort(key=lambda release: release["published_at"], reverse=True)
    before, remaining = template.split(RELEASES_START)
    empty_state, after = remaining.split(RELEASES_END)
    content = "\n".join(release_html(release) for release in published) if published else empty_state.strip()
    return f"{before}{RELEASES_START}\n        {content}\n        {RELEASES_END}{after}"


def build_site(output: Path, releases: list[dict], publication: dict) -> None:
    source = ROOT / "docs"
    templates = Environment(
        loader=FileSystemLoader(source), autoescape=True, undefined=StrictUndefined,
        trim_blocks=True, lstrip_blocks=True, keep_trailing_newline=True,
    )
    templates.filters.update(text=required_text, rows=required_rows, icon=feature_icon)
    pages = {}
    for name, path in (("home", ""), ("privacy", "privacy/"), ("changelog", "changelog/")):
        filename = path + "index.html"
        pages[filename] = templates.get_template(filename).render(
            page=publication[name], path=path, root="../" if path else "",
        )
    pages["changelog/index.html"] = render_changelog(pages["changelog/index.html"], releases)
    shutil.copytree(source, output, dirs_exist_ok=True, ignore=shutil.ignore_patterns("*.html", "site.json"))
    for filename, html in pages.items():
        (output / filename).write_text(html)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", default="kaskajp/plinket")
    parser.add_argument("--output", type=Path, default=ROOT / "build/site")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--seed", action="store_true", help="Create the initial Stowpot publication and print its ID")
    mode.add_argument("--production", action="store_true", help="Require a live Stowpot publication")
    mode.add_argument("--export", type=Path, help="Build from Stowpot and save the rendered publication's source outside the site")
    mode.add_argument("--snapshot", action="store_true", help="Build from STOWPOT_PUBLICATION_JSON in GitHub Actions")
    args = parser.parse_args()
    if args.seed:
        print(seed_publication())
        return
    if args.export and args.export.resolve().is_relative_to(args.output.resolve()):
        parser.error("Choose an export path outside the public site")
    publication = load_snapshot() if args.snapshot else load_publication(args.production or args.export is not None)
    build_site(args.output, fetch_releases(args.repository), publication)
    if args.export:
        args.export.write_text(json.dumps(publication, ensure_ascii=False))
    print(f"Website built in {args.output}")


if __name__ == "__main__":
    main()
