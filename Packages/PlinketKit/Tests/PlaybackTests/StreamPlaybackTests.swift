import Foundation
@testable import Playback
import Subsonic
import Testing

@MainActor
struct StreamPlaybackTests {
    private let songs = [makeSong("a"), makeSong("b"), makeSong("c")]
    private let engine = FakeEngine()

    @Test func stalledStreamRefreshesItsURLAndResumesWithoutLosingQueuePosition() throws {
        let player = makePlayer()
        defer { player.shutDown() }
        player.play(songs: songs, startingAt: 1)
        let first = try #require(engine.loadedItem)
        let next = engine.preloadedItem
        engine.emit(.progressed(position: 42, duration: 200))

        player.checkStreamProgress(since: 0)
        #expect(engine.loadedItem == first)
        player.checkStreamProgress(since: 42)

        let retry = try #require(engine.loadedItem)
        #expect(retry.url != first.url && retry.id == first.id)
        #expect(engine.loadedStartPosition == 42 && engine.preloadedItem == next)
        #expect(player.currentIndex == 1 && player.isPlaying && engine.isPlaying)
        #expect(player.error == nil)
    }

    @Test func repeatedZeroTicksStopOnTheSameSongAndAllowManualRetry() {
        let player = makePlayer()
        defer { player.shutDown() }
        player.play(songs: songs)
        for _ in 0..<2 {
            engine.emit(.progressed(position: 0, duration: 200))
            player.checkStreamProgress(since: 0)
        }
        #expect(!player.isPlaying && !engine.isPlaying && !player.isBuffering)
        #expect(player.error?.songTitle == songs[0].title)
        #expect(engine.loadCount == 2 && player.currentIndex == 0)

        player.play()
        #expect(engine.loadCount == 3 && engine.isPlaying && player.error == nil)
    }

    @Test func failedRetryDoesNotSkipThroughPlaylist() throws {
        let player = makePlayer()
        player.play(songs: songs)
        player.checkStreamProgress(since: 0)
        let item = try #require(engine.loadedItem)
        engine.emit(.failed(itemID: item.id, message: "Offline"))
        #expect(!player.isPlaying && player.currentIndex == 0)
        #expect(player.error?.message == "Offline")
    }

    @Test func connectionLossRetriesOnlyTheActiveStreamAndRearmsAfterPlayback() throws {
        let player = makePlayer()
        defer { player.shutDown() }
        player.play(songs: songs)
        let previous = try #require(engine.loadedItem)
        player.next()
        let current = try #require(engine.loadedItem)
        engine.emit(.streamInterrupted(itemID: previous.id, message: "Lost connection"))
        #expect(engine.loadedItem == current)

        engine.emit(.streamInterrupted(itemID: current.id, message: "Lost connection"))
        #expect(engine.loadCount == 3 && player.currentIndex == 1)
        engine.emit(.progressed(position: 5, duration: 200))
        engine.emit(.streamInterrupted(itemID: current.id, message: "Lost connection"))
        #expect(engine.loadedStartPosition == 5 && player.isPlaying)
    }

    @Test func userSkipAndAutomaticAdvanceEachGetTheirOwnRecoveryAttempt() {
        let player = makePlayer()
        defer { player.shutDown() }
        player.play(songs: songs)
        player.checkStreamProgress(since: 0)
        player.next()
        player.checkStreamProgress(since: 0)
        #expect(engine.loadCount == 4 && engine.isPlaying)
        engine.finishCurrentItem()
        player.checkStreamProgress(since: 0)
        #expect(engine.loadCount == 5 && player.currentIndex == 2 && engine.isPlaying)
    }

    @Test func pauseAndLocalPlaybackNeverTriggerStreamRecovery() {
        let player = makePlayer(downloaded: true)
        player.play(songs: songs)
        player.pause()
        player.checkStreamProgress(since: 0)
        #expect(engine.loadCount == 1 && !engine.isPlaying)
        player.next()
        player.play()
        player.checkStreamProgress(since: 0)
        #expect(engine.loadCount == 2 && engine.loadedItem?.url.isFileURL == true)
        player.shutDown()
    }

    @Test func carPlayClockStopsWhileWaitingAndResumesWhenBufferingEnds() throws {
        let player = makePlayer()
        defer { player.shutDown() }
        player.play(songs: songs)
        let item = try #require(engine.loadedItem)
        engine.emit(.bufferingChanged(itemID: item.id, isBuffering: true))
        let waiting = PlayerState(player)
        #expect(waiting.isPlaying && !waiting.isAdvancing)
        engine.emit(.bufferingChanged(itemID: item.id, isBuffering: false))
        let playing = PlayerState(player)
        #expect(playing.isAdvancing && !playing.isSameTimeline(as: waiting))
    }

    private func makePlayer(downloaded: Bool = false) -> PlayerController {
        PlayerController(engine: engine, streamURL: { song in
            URL(string: "https://example.test/stream?id=\(song.id)&salt=\(UUID())")!
        }, localURL: { song in
            downloaded && song.id == "b" ? URL(filePath: "/music/b.flac") : nil
        })
    }
}
