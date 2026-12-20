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

Coolify runs **Plinket Website** on `plinket.4z.nu`. At startup the container reads Plinket’s JSON publication from the private [Stowpot](https://github.com/kaskajp/stowpot) service and published release notes from the public GitHub API. The generator renders the templates in `docs/` into `build/site/`. Nginx serves the static output without CMS credentials. A failed fetch or invalid publication stops startup before the new container can serve traffic.

### Edit content

Edit **Plinket · plinket.4z.nu** in the production 4z Stowpot instance. Redeploy **Plinket Website** in Coolify or run **Deploy website** on `main` to publish the revision. The publication contains the homepage copy, features, FAQ, privacy policy, changelog introduction and page metadata. Use plain text. The templates escape HTML and keep navigation, contact and download links fixed. Feature icons can be `album`, `cassette` or `headphones`. Follow the structure in [the example publication](docs/site.json). Only local development and CI use the example by default.

To initialize a new instance over HTTPS or loopback, set `STOWPOT_URL` and a temporary `STOWPOT_WRITE_TOKEN` in your local shell. After installing the dependencies below, run `python3 scripts/build-site.py --seed` once. Save the printed item ID and unset the write token. Identical seeds reuse the same idempotency key. A changed example can create a separate item.

### Configure Coolify

Build the root `Dockerfile` from `main`. Use port 8080, health path `/` and the domain `https://plinket.4z.nu`. Set three production runtime variables only. Keep them out of build arguments and preview environments.

| Variable | Value |
| --- | --- |
| `STOWPOT_URL` | Internal 4z CMS origin on the Coolify network, or an HTTPS origin |
| `STOWPOT_PUBLICATION_ID` | UUID of Plinket’s JSON item |
| `STOWPOT_READ_TOKEN` | Dedicated read-only credential |

GitHub Actions runs tests and checks the image before requesting a deployment through Coolify. Set the repository variable `PLINKET_COOLIFY_APP` to the application UUID and the secret `PLINKET_COOLIFY_TOKEN` to a read and deploy token restricted to that application. Keep Coolify auto-deploy and previews off to avoid duplicate deployments. Pull requests only run checks.

Pushes to `main` that change the website or its build trigger the workflow. Publishing, editing, unpublishing or deleting a GitHub release dispatches a fresh run on the default branch. Workflows that create releases with `GITHUB_TOKEN` must explicitly dispatch **Deploy website**.

### Local build

Use Python 3.12 or later.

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
