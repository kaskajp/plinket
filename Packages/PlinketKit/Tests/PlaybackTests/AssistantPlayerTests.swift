import Foundation
@testable import Playback
import Subsonic
import Testing

private struct Music: AssistantLibrary {
    let tracks = [Song(id: "a", title: "North", artist: "Evening", coverArtID: "private-art"),
                  Song(id: "b", title: "South", artist: "Evening")]
    let record = Album(id: "record", name: "Evening")
    let list = Playlist(id: "list", name: "Evening drive", owner: "private-owner")

    func search(_ text: String, artistCount: Int, albumCount: Int, songCount: Int) async throws -> SearchResult {
        text == "Evening" ? SearchResult(albums: [record], songs: tracks) : SearchResult()
    }

    func album(id: String) async throws -> AlbumDetail { AlbumDetail(album: record, songs: tracks) }
    func playlist(id: String) async throws -> PlaylistDetail { PlaylistDetail(playlist: list, songs: tracks.reversed()) }
    func playlists() async throws -> [Playlist] { [list] }
}

@MainActor
struct AssistantPlayerTests {
    private let engine = FakeEngine()
    private let player: PlayerController
    private let assistant: AssistantPlayer

    init() {
        player = PlayerController(engine: engine, streamURL: { _ in URL(string: "https://private-server.test/")! })
        assistant = AssistantPlayer(library: Music(), player: player)
    }

    @discardableResult
    private func send(_ action: String, _ fields: [String: String] = [:], expired: Bool = false) async throws -> String {
        var request: [String: Any] = fields
        request["type"] = "command"
        request["action"] = action
        request["id"] = "test"
        request["expiresAt"] = Date().timeIntervalSince1970 + (expired ? -1 : 15)
        let command = try JSONDecoder().decode(PlayerMessage.self, from: JSONSerialization.data(withJSONObject: request))
        return try await String(decoding: assistant.execute(command), as: UTF8.self)
    }

    @Test func searchAndStatusExposeMusicWithoutAccountOrStreamDetails() async throws {
        let result = try await send("search", ["query": "Evening"])
        #expect(result.contains("North") && result.contains("Evening drive"))
        #expect(!result.contains("private-"))
        #expect(engine.loadedItem == nil)
        let status = try await send("select", ["kind": "song", "itemId": "a", "mode": "play"])
        #expect(status.contains("North") && !status.contains("private-"))
        #expect(engine.isPlaying)
        try await send("select", ["kind": "playlist", "itemId": "list", "mode": "next"])
        #expect(player.queue.items.map(\.id) == ["a", "b", "a"])
        try await send("next")
        #expect(player.currentSong?.title == "South")
        try await send("pause")
        #expect(!engine.isPlaying)
        try await send("resume")
        #expect(engine.isPlaying)
    }

    @Test func staleResultsAndExpiredCommandsLeaveTheCurrentQueueIntact() async throws {
        try await send("search", ["query": "Evening"])
        try await send("select", ["kind": "album", "itemId": "record", "mode": "play"])
        try await send("search", ["query": "Unknown"])
        await #expect(throws: (any Error).self) {
            try await send("select", ["kind": "song", "itemId": "a", "mode": "play"])
        }
        await #expect(throws: (any Error).self) { try await send("pause", expired: true) }
        #expect(engine.isPlaying && player.queue.items.map(\.id) == ["a", "b"])
    }
}
