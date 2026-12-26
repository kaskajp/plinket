import Foundation
import Subsonic

protocol AssistantLibrary: Sendable {
    func search(_ text: String, artistCount: Int, albumCount: Int, songCount: Int) async throws -> SearchResult
    func album(id: String) async throws -> AlbumDetail
    func playlist(id: String) async throws -> PlaylistDetail
    func playlists() async throws -> [Playlist]
}

extension SubsonicClient: AssistantLibrary {}

struct PlayerMessage: Decodable {
    let type: String
    let code: String?
    let tag: String?
    let id: String?
    let action: String?
    let expiresAt: TimeInterval?
    let query: String?
    let kind: String?
    let itemId: String?
    let mode: String?
    let seconds: Int?

    func checkDeadline() throws {
        try Task.checkCancellation()
        guard let expiresAt, expiresAt > Date().timeIntervalSince1970 else { throw CommandError.expired }
    }
}

private enum CommandError: Error { case expired, unavailable }

private struct Track: Encodable {
    let id: String
    let title: String
    let artist: String?
    let album: String?
    let seconds: Int?

    init(_ song: Song) {
        id = song.id
        title = song.title
        artist = song.artist
        album = song.album
        seconds = song.duration
    }
}

private struct CollectionMatch: Encodable {
    let id: String
    let name: String
    let artist: String?
    let year: Int?
}

private struct Matches: Encodable {
    let songs: [Track]
    let albums: [CollectionMatch]
    let playlists: [CollectionMatch]
}

private struct Status: Encodable {
    let playing: Bool
    let buffering: Bool
    let position: Int
    let current: Track?
    let upcoming: [Track]
    let queueSize: Int
    let shuffled: Bool
    let repeatMode: RepeatMode
}

private struct Reply<Result: Encodable>: Encodable {
    let id: String
    let result: Result
}

@MainActor
final class AssistantPlayer {
    private let library: any AssistantLibrary
    private let player: PlayerController
    private var songs: [Song] = []
    private var albums: [Album] = []
    private var playlists: [Playlist] = []

    init(library: any AssistantLibrary, player: PlayerController) {
        self.library = library
        self.player = player
    }

    func execute(_ message: PlayerMessage) async throws -> Data {
        guard message.type == "command", let id = message.id else { throw CommandError.unavailable }
        try message.checkDeadline()
        if message.action == "search" {
            let matches = try await search(message)
            return try JSONEncoder().encode(Reply(id: id, result: matches))
        }
        if message.action == "select" {
            try await select(message)
        } else if message.action != "status" {
            try transport(message)
        }
        let status = Status(
            playing: player.isPlaying, buffering: player.isBuffering, position: Int(player.position),
            current: player.currentSong.map(Track.init),
            upcoming: player.entries.dropFirst((player.currentIndex ?? -1) + 1).prefix(10).map { Track($0.item) },
            queueSize: player.entries.count, shuffled: player.isShuffled, repeatMode: player.repeatMode
        )
        return try JSONEncoder().encode(Reply(id: id, result: status))
    }

    private func search(_ message: PlayerMessage) async throws -> Matches {
        guard let query = message.query?.trimmingCharacters(in: .whitespacesAndNewlines),
              (1...160).contains(query.count) else { throw CommandError.unavailable }
        songs = []
        albums = []
        playlists = []
        async let lists = library.playlists()
        let result = try await library.search(query, artistCount: 0, albumCount: 10, songCount: 20)
        let available = (try? await lists) ?? []
        try message.checkDeadline()
        songs = Array(result.songs.prefix(20))
        albums = Array(result.albums.prefix(10))
        playlists = Array(available.lazy.filter { $0.name.localizedStandardContains(query) }.prefix(10))
        return Matches(
            songs: songs.map(Track.init),
            albums: albums.map { CollectionMatch(id: $0.id, name: $0.name, artist: $0.artist, year: $0.year) },
            playlists: playlists.map { CollectionMatch(id: $0.id, name: $0.name, artist: nil, year: nil) }
        )
    }

    private func select(_ message: PlayerMessage) async throws {
        guard let id = message.itemId else { throw CommandError.unavailable }
        let tracks: [Song]
        switch message.kind {
        case "song":
            tracks = songs.filter { $0.id == id }
        case "album" where albums.contains(where: { $0.id == id }):
            tracks = try await library.album(id: id).songs
        case "playlist" where playlists.contains(where: { $0.id == id }):
            tracks = try await library.playlist(id: id).songs
        default:
            throw CommandError.unavailable
        }
        try message.checkDeadline()
        guard !tracks.isEmpty else { throw CommandError.unavailable }
        switch message.mode {
        case "play": player.play(songs: tracks)
        case "next": player.playNext(tracks)
        case "append": player.addToQueue(tracks)
        default: throw CommandError.unavailable
        }
    }

    private func transport(_ message: PlayerMessage) throws {
        guard !player.queue.isEmpty else { throw CommandError.unavailable }
        switch message.action {
        case "pause": player.pause()
        case "resume": player.play()
        case "previous": player.previous()
        case "next":
            guard player.currentIndex != player.entries.count - 1 || player.repeatMode == .all else {
                throw CommandError.unavailable
            }
            player.next()
        case "seek":
            guard let seconds = message.seconds, (0...86400).contains(seconds) else { throw CommandError.unavailable }
            player.seek(to: TimeInterval(seconds))
        case "repeat_one": player.setRepeat(.one)
        case "repeat_all": player.setRepeat(.all)
        case "repeat_off": player.setRepeat(.off)
        case "shuffle_on": player.setShuffle(true)
        case "shuffle_off": player.setShuffle(false)
        default: throw CommandError.unavailable
        }
    }
}
