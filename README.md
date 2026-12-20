# plinket
Native music player for your Navidrome library on iPhone, iPad, Mac and Android.

Album-first, intentional listening: browse albums, artists, playlists and favorites, search, play with a simple queue. Scrobbles to your server, supports lock screen / media keys, AirPlay and CarPlay. No discovery, mixes or radio.

For the Android app, see the [build and test instructions](Android/README.md). The Apple clients use the Xcode setup below.

## Apple requirements
- Xcode 27, iOS 27 / macOS 27
- [XcodeGen](https://github.com/yonaskolb/XcodeGen): `brew install xcodegen`
- A Navidrome (or other Subsonic API) server

## Apple setup
```sh
xcodegen generate      # creates Plinket.xcodeproj (not checked in)
open Plinket.xcodeproj
```
Set your development team in `project.yml` (`DEVELOPMENT_TEAM`) to run on devices and avoid repeated macOS keychain prompts between rebuilds.

Tests for the logic package:
```sh
swift test --package-path Packages/PlinketKit
```

## Offline listening
Download an album from its track list or a song from its context menu. Completed
downloads appear in **Downloads** and play from local storage, including after a
restart without a network connection. Plinket keeps downloads in private storage, separate from the library cache,
scoped to each server and account, and excluded from backups.

Settings → Downloads controls downloading, Original/Opus/MP3 encoding, cellular
access (off by default), and the storage limit (5 GB by default). Original uses the
server's original file; Opus/MP3 require server transcoding and device playback
support. Unsupported or incorrectly transcoded responses are reported, not saved
as completed songs. Hotspots and other expensive connections follow the cellular
setting. Transfers are foreground work, not a background download service; a lost
connection pauses the queue, and interrupted transfers restart rather than resume
partway. Unfinished transfers are discarded on app restart and can be downloaded
again. Disabling downloads cancels pending work but keeps completed files.

The storage overview counts completed songs and their albums/artists. Delete all
downloads requires confirmation and removes local music only. Signing out stops
transfers but keeps completed downloads for the next sign-in to that same account.

## Layout
```
Android/             Kotlin and Compose app with Media3 playback
App/                 SwiftUI app (one multiplatform target)
  Shared/            views shared by iOS and macOS
  iOS/               tab root, mini player, Now Playing, CarPlay
  macOS/             split view root, player bar, menu commands
Packages/PlinketKit/
  Subsonic/          API client, token auth, models, Keychain credentials
  Library/           cached library store, star/unstar, image cache
  Playback/          queue, AVQueuePlayer engine, Now Playing, scrobbling
  Downloads/         durable offline files, settings, storage and network policy
  Feedback/          report validation and submission to the developer’s relay
```

## Problem reports

**About Plinket → Report a Problem** opens a native form on iPhone, iPad, Mac and Android.
Reports include a summary, description, up to three optional screenshots, app/OS
version and language. Screenshots are resized and re-encoded without source
metadata. Failed submissions keep the draft open for retry; a success message
appears only after the relay confirms receipt.

The relay runs on a Raspberry Pi with Node.js 24 or Docker and keeps the Linear
credential off the device. See [feedback-relay/README.md](feedback-relay/README.md)
for setup, HTTPS, tests and operational limits. The `PLINKET_FEEDBACK_URL` build
setting points to `https://plinketreport.4z.nu/report`. Builds with an empty or
invalid setting explain that reporting is unavailable and disable Send. The relay
must be deployed before shipping this feature; it has not been deployed as part
of the source change.

## Releasing
Add notes under `## [Unreleased]` in `CHANGELOG.md` as you go. To release:
1. Set Version and Build in Xcode (target → General → Identity).
2. With everything committed, run `scripts/release.sh`, then `git push --follow-tags`.
3. On [GitHub Releases](https://github.com/kaskajp/plinket/releases/new), select the pushed tag, use the app version and build as the title, and copy that version's notes from `CHANGELOG.md` into the release description. Review the notes and publish the release. Leave **Set as a pre-release** unchecked for a public release.

The script reads Version and Build from the Xcode project, files the Unreleased notes under `## [Version (Build)] - date`, copies the numbers into `project.yml` so the next `xcodegen generate` keeps them, then commits and tags `vVersion-build.Build`. Run it before regenerating the project, or the regenerated project resets Version and Build to what `project.yml` has.

Published GitHub release notes are the source for the [website changelog](https://plinket.4z.nu/changelog/). `CHANGELOG.md` remains the development log; the website never reads it. To correct public notes, edit the release description on GitHub and save. Publishing or editing a release automatically rebuilds the website; drafts and prereleases are excluded. Unpublishing or deleting a release also rebuilds the page. No website edit is needed, and before the first release the page shows an empty state.

On iPhone and iPad, **About Plinket → What’s New** reads a copy of `CHANGELOG.md` bundled with the app. It works offline and includes unpublished TestFlight notes: nonempty Unreleased notes appear under **In This Build**, followed by versioned history. Keep notes up to date before archiving a build; publishing a GitHub release is not required for the in-app changelog.

## Website

The website is static. The build reads one JSON publication from [Stowpot](https://github.com/kaskajp/stowpot) and the published release notes from GitHub. It renders the templates in `docs/` into `build/site/` for GitHub Pages. Visitors load local artwork and fonts. The browser never needs a CMS token.

### Edit content

Edit the existing Plinket item in Stowpot, then export and publish the approved revision as described below. The publication contains the homepage copy, features, FAQ, privacy policy, changelog introduction and page metadata. Use plain text. The templates escape HTML and keep navigation, contact and download links fixed. Feature icons can be `album`, `cassette` or `headphones`. Follow the structure in [the example publication](docs/site.json). The example also supplies local builds and pull requests.

For a new instance, set `STOWPOT_URL` and a temporary `STOWPOT_WRITE_TOKEN` in your local shell. After installing the dependencies below, run `python3 scripts/build-site.py --seed` once. Save the printed item ID and unset the write token. Identical seeds reuse the same idempotency key. A changed example can create a separate item.

### Configure GitHub Pages

Use GitHub Actions as the Pages source and keep the custom domain `plinket.4z.nu`. The CMS stays private. GitHub builds from an approved snapshot of the public copy so release events can rebuild the site while the CMS is offline.

On a machine with CMS access, export `STOWPOT_URL`, `STOWPOT_PUBLICATION_ID` and a dedicated `STOWPOT_READ_TOKEN`. Use the Python environment described below. Build the site and review the rendered pages and the exported JSON before publishing. The entire JSON value must be suitable for public distribution.

```sh
python3 scripts/build-site.py --export build/publication.json
gh variable set STOWPOT_PUBLICATION_JSON --repo kaskajp/plinket < build/publication.json
gh workflow run pages.yml --ref main --repo kaskajp/plinket
```

The export contains the content value only. Keep credentials out of Actions. A build stops on missing or invalid content and leaves the previous deployment online. Pull requests use the example and never deploy. Rebuilding without a new export reuses the last approved copy.

Pushes to `main` that change the site, generator, dependencies or workflow trigger a rebuild. Publishing, editing, unpublishing or deleting a GitHub release dispatches a fresh build on the default branch. Workflows that create releases with `GITHUB_TOKEN` must explicitly dispatch **Deploy website**.

If an update fails, open the failed **Deploy website** run in Actions and inspect its logs. After fixing the cause, choose **Re-run all jobs**, or start a fresh **Run workflow** on `main`. A fresh run fetches the current release notes again. From an authenticated GitHub CLI:

```sh
gh workflow run pages.yml --ref main --repo kaskajp/plinket
gh run list --workflow pages.yml --repo kaskajp/plinket
gh run view <run-id> --log-failed --repo kaskajp/plinket
```

To build locally (Python 3.12+ and an authenticated [GitHub CLI](https://cli.github.com/)):

```sh
python3 -m venv build/site-venv
source build/site-venv/bin/activate
python3 -m pip install -r scripts/requirements-site.txt
python3 -m unittest discover -s scripts -p 'test_build_site.py'
python3 scripts/build-site.py
python3 -m http.server 8000 --directory build/site
```

Open `http://localhost:8000/`. To test the CMS, export the three read settings above and run `python3 scripts/build-site.py --production`. Local Stowpot instances can use HTTP on loopback. A partially configured build fails even without `--production`. Generated files stay in the ignored `build/` directory; do not copy them back into `docs/`.

## App Store art
`scripts/render-store-art.swift` renders the product page header and search results images into `build/store-art/`. The tagline is set at the top of the script.

Screenshots must not show real album artwork, so take them against the sample library: invented artists and albums with generated abstract covers, served over the Subsonic API on `127.0.0.1:4533`.

```sh
scripts/sample-library/server.py --dump build/sample-library/library.json
scripts/sample-library/render-covers.swift build/sample-library
scripts/sample-library/server.py
```

Then launch a debug build with `PLINKET_DEBUG_SERVER=http://127.0.0.1:4533` and any username and password, plus the launch options below to open the screen you want.

## Debug launch options
Debug builds read these environment variables (ignored in release):
`PLINKET_DEBUG_SERVER`, `PLINKET_DEBUG_USER`, `PLINKET_DEBUG_PASSWORD` (auto sign-in), `PLINKET_DEBUG_SECTION`, `PLINKET_DEBUG_SEARCH`, `PLINKET_DEBUG_OPEN_ALBUM`, `PLINKET_DEBUG_PLAY_ALBUM`, `PLINKET_DEBUG_NOW_PLAYING`, `PLINKET_DEBUG_WINDOW_SNAPSHOT`.

## CarPlay
Both device and Simulator builds include the `com.apple.developer.carplay-audio` entitlement. For device builds, use the Apple Developer team granted CarPlay audio access and a provisioning profile that includes the entitlement. If an existing profile predates the approval, regenerate it before signing.

To test in the Simulator, choose I/O → External Displays → CarPlay. Connect an iPhone to a CarPlay receiver to test on hardware. Sign in on the iPhone first; CarPlay shares its library, queue and playback controls.
