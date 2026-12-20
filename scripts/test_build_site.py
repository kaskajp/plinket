import importlib.util
import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import MagicMock, patch


spec = importlib.util.spec_from_file_location("build_site", Path(__file__).with_name("build-site.py"))
site = importlib.util.module_from_spec(spec)
spec.loader.exec_module(site)


def release(tag: str, published: str, notes: str = "<p>Release notes.</p>") -> dict:
    return {
        "tag_name": tag,
        "published_at": published,
        "html_url": f"https://github.com/kaskajp/plinket/releases/tag/{tag}",
        "body_html": notes,
        "draft": False,
        "prerelease": False,
    }


class ChangelogTests(unittest.TestCase):
    def setUp(self) -> None:
        self.template = (site.ROOT / "docs/changelog/index.html").read_text()

    def test_published_releases_use_publication_order_and_render_notes(self) -> None:
        older = release("v2.0.0", "2026-10-01T12:00:00Z")
        newer = release("v1.1.1", "2026-11-06T12:00:00Z", "<h3>Fixed</h3><ul><li>Playback &amp; queue</li></ul>")

        result = site.render_changelog(self.template, [older, newer])

        self.assertLess(result.index("<h2>v1.1.1</h2>"), result.index("<h2>v2.0.0</h2>"))
        self.assertIn('<time datetime="2026-11-06">November 6, 2026</time>', result)
        self.assertIn(f'href="{newer["html_url"]}"', result)
        self.assertIn(newer["body_html"], result)
        self.assertNotIn('class="empty-state"', result)

    def test_drafts_and_prereleases_leave_empty_state(self) -> None:
        draft = release("draft", "2026-11-06T12:00:00Z") | {"draft": True, "published_at": None}
        prerelease = release("preview", "2026-11-06T12:00:00Z") | {"prerelease": True}

        result = site.render_changelog(self.template, [draft, prerelease])

        self.assertIn("No release notes have been published on GitHub yet.", result)
        self.assertNotIn('<article class="release">', result)

    def test_no_releases_preserves_empty_state(self) -> None:
        result = site.render_changelog(self.template, [])

        self.assertIn("No release notes have been published on GitHub yet.", result)

    def test_release_metadata_is_escaped_without_escaping_rendered_markdown(self) -> None:
        entry = release('v1.0.0 & "special"', "2026-11-06T12:00:00Z", '<p><a href="https://example.com">Details</a></p>')

        result = site.render_changelog(self.template, [entry])

        self.assertIn("<h2>v1.0.0 &amp; &quot;special&quot;</h2>", result)
        self.assertIn('tag/v1.0.0 &amp; &quot;special&quot;"', result)
        self.assertIn(entry["body_html"], result)

    def test_build_replaces_edited_notes_and_preserves_website_assets(self) -> None:
        entry = release("v1.0.0", "2026-11-06T12:00:00Z", "<p>Original notes.</p>")
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "site"
            site.build_site(output, [entry], site.example_publication())
            entry["body_html"] = "<p>Updated notes.</p>"

            site.build_site(output, [entry], site.example_publication())

            result = (output / "changelog/index.html").read_text()
            self.assertIn("Updated notes.", result)
            self.assertNotIn("Original notes.", result)
            self.assertEqual((output / "CNAME").read_bytes(), (site.ROOT / "docs/CNAME").read_bytes())
            self.assertEqual((output / "icon.png").read_bytes(), (site.ROOT / "docs/icon.png").read_bytes())
            self.assertEqual((site.ROOT / "docs/changelog/index.html").read_text(), self.template)

    def test_missing_notes_have_a_clear_fallback(self) -> None:
        result = site.render_changelog(self.template, [release("v1.0.0", "2026-11-06T12:00:00Z", "")])

        self.assertIn("No release notes were provided.", result)

    def test_app_notes_stay_out_of_website_until_published_as_a_release(self) -> None:
        published = release("v1.0.0", "2026-11-06T12:00:00Z", "<p>Public release notes.</p>")
        draft = release("v1.1.0", "2026-11-15T12:00:00Z", "<p>Draft release notes.</p>") | {"draft": True}
        preview = release("v1.2.0-beta", "2026-11-15T12:00:00Z", "<p>Preview release notes.</p>") | {"prerelease": True}
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "checkout"
            shutil.copytree(site.ROOT / "docs", root / "docs")
            (root / "CHANGELOG.md").write_text(
                "# Changelog\n\n## [Unreleased]\nUnreleased app notes.\n\n"
                "## [1.1.0 (2)] - 2026-11-15\nVersioned TestFlight notes.\n"
            )
            output = Path(directory) / "site"
            with patch.object(site, "ROOT", root):
                site.build_site(output, [published, draft, preview], site.example_publication())

                result = (output / "changelog/index.html").read_text()
                self.assertIn("Public release notes.", result)
                self.assertNotIn("Draft release notes.", result)
                self.assertNotIn("Preview release notes.", result)
                self.assertNotIn("Unreleased app notes.", result)
                self.assertNotIn("Versioned TestFlight notes.", result)
                self.assertFalse((output / "CHANGELOG.md").exists())

                site.build_site(output, [published, draft | {"draft": False}, preview], site.example_publication())

                self.assertIn("Draft release notes.", (output / "changelog/index.html").read_text())

    def test_missing_rendered_notes_fails_instead_of_silently_omitting_them(self) -> None:
        entry = release("v1.0.0", "2026-11-06T12:00:00Z")
        del entry["body_html"]

        with self.assertRaises(KeyError):
            site.render_changelog(self.template, [entry])


class PublicationTests(unittest.TestCase):
    settings = {
        "STOWPOT_URL": "https://cms.example.org",
        "STOWPOT_READ_TOKEN": "private-read-token",
        "STOWPOT_PUBLICATION_ID": "7eb72801-4dab-4aa3-84d0-926128885623",
    }

    def test_only_unconfigured_development_can_use_example_content(self) -> None:
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(site.load_publication(False), site.example_publication())
            with self.assertRaises(ValueError):
                site.load_publication(True)
            os.environ["STOWPOT_URL"] = self.settings["STOWPOT_URL"]
            with self.assertRaises(ValueError):
                site.load_publication(False)

    @patch.dict(os.environ, settings, clear=True)
    def test_internal_cms_reads_the_configured_item_only(self) -> None:
        os.environ["STOWPOT_URL"] = "http://fourz-cms-000000000000000000000000:8080"
        with patch.object(site, "get_json") as read:
            read.return_value = {"content": {"format": "json", "value": {"home": "from CMS"}}}
            self.assertEqual(site.load_publication(True), {"home": "from CMS"})
            connection, path, headers = read.call_args.args
            self.assertEqual(connection.host, "fourz-cms-000000000000000000000000")
            self.assertEqual(connection.port, 8080)
            self.assertEqual(path, "/v1/items/" + self.settings["STOWPOT_PUBLICATION_ID"])
            self.assertEqual(headers["Authorization"], "Bearer private-read-token")

    @patch.dict(os.environ, settings, clear=True)
    def test_plain_http_lookalike_does_not_receive_a_token(self) -> None:
        os.environ["STOWPOT_URL"] = "http://fourz-cms-000000000000000000000000.example.org:8080"
        with patch.object(site, "get_json") as read, self.assertRaises(ValueError):
            site.load_publication(True)
        read.assert_not_called()

    @patch.dict(os.environ, settings, clear=True)
    def test_server_copy_reaches_all_pages_as_text_without_credentials(self) -> None:
        publication = site.example_publication()
        publication["home"]["intro"] = '<script>alert("music")</script>'
        publication["home"]["faq"] = [{"question": "New question?", "answer": "New answer."}]
        publication["privacy"]["sections"][0]["paragraphs"] = ["Revised policy."]
        publication["changelog"]["intro"] = "New release intro."
        with patch.object(site, "Stowpot") as client, tempfile.TemporaryDirectory() as directory:
            read = client.return_value.get_item
            read.return_value = {"content": {"format": "json", "value": publication}}
            output = Path(directory)
            site.build_site(output, [], site.load_publication(True))

            read.assert_called_once_with(self.settings["STOWPOT_PUBLICATION_ID"])
            home = (output / "index.html").read_text()
            self.assertIn("&lt;script&gt;", home)
            self.assertNotIn("<script>", home)
            self.assertIn("New answer.", home)
            self.assertIn("Revised policy.", (output / "privacy/index.html").read_text())
            self.assertIn("New release intro.", (output / "changelog/index.html").read_text())
            self.assertFalse((output / "site.json").exists())
            self.assertFalse((output / "layout.html").exists())
            for page in output.rglob("*.html"):
                self.assertNotIn(self.settings["STOWPOT_READ_TOKEN"], page.read_text())

    @patch.dict(os.environ, settings, clear=True)
    def test_bad_format_or_outage_never_silently_substitutes_examples(self) -> None:
        with patch.object(site, "Stowpot") as client:
            read = client.return_value.get_item
            read.return_value = {"content": {"format": "markdown", "value": "Wrong item"}}
            with self.assertRaises(ValueError):
                site.load_publication(True)
            read.side_effect = TimeoutError()
            with self.assertRaises(TimeoutError):
                site.load_publication(True)

    def test_invalid_publication_cannot_overwrite_the_previous_build(self) -> None:
        publication = site.example_publication()
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            site.build_site(output, [], publication)
            original = (output / "index.html").read_text()
            publication["home"]["intro"] = "Unpublished edit"
            publication["privacy"]["sections"] = []
            with self.assertRaises(ValueError):
                site.build_site(output, [], publication)
            self.assertEqual((output / "index.html").read_text(), original)

    def test_untrusted_image_paths_are_rejected(self) -> None:
        publication = site.example_publication()
        publication["home"]["features"][0]["icon"] = "https://example.com/tracker"
        with tempfile.TemporaryDirectory() as directory, self.assertRaises(ValueError):
            site.build_site(Path(directory), [], publication)


class FetchTests(unittest.TestCase):
    def test_all_api_pages_are_combined(self) -> None:
        first = release("v2.0.0", "2026-11-06T12:00:00Z")
        second = release("v1.0.0", "2026-10-01T12:00:00Z")
        with patch.object(site, "get_json", side_effect=[[first] * 100, [second]]) as fetch:
            result = site.fetch_releases("kaskajp/plinket")

        self.assertEqual(result, [first] * 100 + [second])
        self.assertEqual(fetch.call_args_list[1].args[1], "/repos/kaskajp/plinket/releases?per_page=100&page=2")
        self.assertEqual(fetch.call_args.args[2]["Accept"], "application/vnd.github.html+json")

    def test_api_failure_aborts_build_instead_of_publishing_empty_state(self) -> None:
        with patch.object(site, "get_json", side_effect=TimeoutError()), self.assertRaises(TimeoutError):
            site.fetch_releases("kaskajp/plinket")

    def test_redirect_is_not_followed_with_credentials(self) -> None:
        connection = MagicMock()
        connection.getresponse.return_value.__enter__.return_value.status = 302
        with self.assertRaisesRegex(RuntimeError, "HTTP 302"):
            site.get_json(connection, "/v1/items", {"Authorization": "Bearer private"})
        connection.request.assert_called_once()
        connection.close.assert_called_once()


if __name__ == "__main__":
    unittest.main()
