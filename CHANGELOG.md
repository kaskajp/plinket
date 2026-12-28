# Changelog

All notable changes to Plinket are documented here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses [Semantic Versioning](https://semver.org/).

Versions are shown as Version (Build), matching the app. Add notes under Unreleased as you go; `scripts/release.sh` files them under the version and build set in Xcode when you release.

The public website changelog is generated from published [GitHub release notes](https://github.com/kaskajp/plinket/releases), not this file. See [Releasing](README.md#releasing) for publishing and updating those notes.

## [Unreleased]

## [1.2.0 (4)] - 2026-12-28

### Added
- Pair a player with ChatGPT in Settings → Assistants to find music, queue songs, albums and playlists, and control playback.

### Changed
- The problem report form now explains that reports and optional screenshots go to the developer’s private GitHub inbox.

### Fixed
- If a stream stalls, Plinket tries to resume from where you left off.
- Skipping to the next track reuses audio that Plinket has already loaded.
- The playback clock in CarPlay and Now Playing pauses while audio is buffering.

## [1.1.0 (3)] - 2026-12-14

### Changed
- Report a problem from About Plinket on iPhone, iPad and Mac. You can attach up to three screenshots.
- Read What’s New offline in About Plinket on iPhone and iPad.
- The app name now sits closer to the logo at startup.

## [1.1.0 (2)] - 2026-11-14

### Added
- Open album and artist pages from Now Playing on iPhone and iPad without leaving your browsing context.
- Retry failed searches and album track loads without leaving the page on iPhone, iPad and Mac.
- Album detail headers show track counts and total playing time alongside the release year.
- A subtle buffering indicator with accessibility feedback in the iOS players and Mac player bar while playback waits for audio.
- Report a Problem and What’s New links in About Plinket on iPhone, iPad and Mac.
- Album filters for genre, mood, favorites and minimum star rating, combinable with the selected sort order and available offline.
- Persistent music downloads with Original, Opus and MP3 formats, offline playback, cellular and storage limits, and a download storage overview.
- Clarification in About Plinket on iPhone, iPad and Mac that Plinket is unofficial and not affiliated with or endorsed by Navidrome.
- Album sorting by your server rating, with highest/lowest-first ordering and unrated albums last.
- Ascending and descending album sorting, saved between launches, with missing values kept last.
- Recently Played album sorting using the server's playback history, with unplayed albums last.
- A branded launch screen on iPhone and iPad, with a matching startup screen on iOS and Mac while the saved library and queue are restored.
- Enable CarPlay on iPhone builds, with album, playlist and favorites browsing, playback controls and Up Next.

## [1.0.0 (1)] - 2026-10-19

First version of Plinket, an album-first client for Navidrome and other Subsonic API servers, on iPhone, iPad and Mac (iOS 27 and macOS 27).

### Added
- Sign in to a Navidrome server with token authentication; credentials are kept in the Keychain.
- HTTPS server addresses, with plain HTTP allowed only for servers on your local network.
- Album grid with sorting, plus artists, playlists, favorites and search.
- Album and playlist pages with Play, Shuffle and a favorite button; the song that's playing is highlighted in track lists.
- Star and unstar albums and songs.
- Playback with a queue (play next, add to queue, reorder, shuffle, repeat) that's saved and restored on relaunch.
- Near-gapless playback that preloads the next song.
- Lock screen, Control Center, media key and AirPlay controls.
- Scrobbling to the server, with plays submitted later when the server can't be reached.
- iPhone and iPad: tab layout with a mini player and a full Now Playing screen.
- macOS: sidebar layout with a player bar, a queue inspector, and menu and keyboard commands for playback.
- About screens with links to the website and privacy policy.
- App icon and purple accent color.

[Unreleased]: https://github.com/kaskajp/plinket/compare/v1.2.0-build.4...HEAD
[1.2.0 (4)]: https://github.com/kaskajp/plinket/compare/v1.1.0-build.2...v1.2.0-build.4
[1.1.0 (3)]: https://apps.apple.com/app/plinket/id6824531141
[1.1.0 (2)]: https://github.com/kaskajp/plinket/compare/v1.0.0-build.1...v1.1.0-build.2
[1.0.0 (1)]: https://github.com/kaskajp/plinket/releases/tag/v1.0.0-build.1
