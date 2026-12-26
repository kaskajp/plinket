import Foundation
import Observation
import Subsonic

/// An opt-in connection scoped to one signed-in player.
@MainActor @Observable
public final class AssistantConnection {
    public private(set) var code: String?
    public private(set) var enabled = false
    public private(set) var status = "Not connected"
    private let endpoint: URL
    private let client: SubsonicClient
    private let player: PlayerController
    private let platform: String
    private let restoration: Task<Void, Never>
    private let credentials: CredentialStore
    private var worker: Task<Void, Never>?
    private var socket: URLSessionWebSocketTask?
    private var saved = false

    public init(endpoint: URL, platform: String, client: SubsonicClient, player: PlayerController,
                restoration: Task<Void, Never>) {
        self.endpoint = endpoint
        self.platform = platform
        self.client = client
        self.player = player
        self.restoration = restoration
        credentials = CredentialStore(service: "nu.4z.plinket.assistant." + endpoint.absoluteString)
        do {
            if let token = try credentials.password(for: client.config) {
                start(token: token, saved: true)
            }
        } catch {
            status = "Couldn’t read the saved connection."
        }
    }

    public func pair() {
        guard !enabled else { return }
        start(token: UUID().uuidString + UUID().uuidString, saved: false)
    }

    public func disconnect() {
        guard enabled else { return }
        let previous = socket
        stop()
        Task {
            try? await previous?.send(.string(#"{"type":"disconnect"}"#))
            previous?.cancel(with: .normalClosure, reason: nil)
        }
    }

    private func stop() {
        worker?.cancel()
        worker = nil
        socket = nil
        code = nil
        enabled = false
        status = "Not connected"
        do {
            try credentials.deletePassword(for: client.config)
        } catch {
            status = "Couldn’t erase the saved connection."
        }
        saved = false
    }

    private func start(token: String, saved: Bool) {
        self.saved = saved
        enabled = true
        status = "Connecting…"
        worker = Task {
            await restoration.value
            var delay = 1
            while !Task.isCancelled {
                let connection = URLSession.shared.webSocketTask(with: endpoint)
                socket = connection
                connection.maximumMessageSize = 8192
                connection.resume()
                do {
                    try await listen(connection, token: token)
                    return
                } catch {
                    connection.cancel(with: .goingAway, reason: nil)
                    guard !Task.isCancelled else { return }
                    if !self.saved || connection.closeCode.rawValue == 4003 {
                        stop()
                        status = "Connection ended. Pair again to reconnect."
                        return
                    }
                    if status.hasPrefix("Connected") { delay = 1 }
                    code = nil
                    status = "Reconnecting…"
                    try? await Task.sleep(for: .seconds(delay))
                    delay = min(delay * 2, 60)
                }
            }
        }
    }

    private struct Hello: Encodable {
        let platform: String
        let token: String
        let pair: Bool
    }

    private func listen(_ connection: URLSessionWebSocketTask, token: String) async throws {
        let hello = Hello(platform: platform, token: token, pair: !saved)
        try await connection.send(.string(String(decoding: JSONEncoder().encode(hello), as: UTF8.self)))
        let assistant = AssistantPlayer(library: client, player: player)
        var connected = false
        while !Task.isCancelled {
            let frame = try await connection.receive()
            try Task.checkCancellation()
            guard case .string(let text) = frame else { throw URLError(.badServerResponse) }
            let message = try JSONDecoder().decode(PlayerMessage.self, from: Data(text.utf8))
            switch message.type {
            case "code" where !connected:
                if !saved { try credentials.savePassword(token, for: client.config) }
                saved = true
                code = message.code
                status = "Enter this code on the Plinket consent page within five minutes."
            case "connected" where saved:
                connected = true
                code = nil
                status = "Connected · " + platform + " " + (message.tag ?? "")
            case "revoked":
                stop()
                connection.cancel(with: .normalClosure, reason: nil)
                return
            case "command" where connected:
                let reply: Data
                do {
                    reply = try await assistant.execute(message)
                } catch {
                    reply = try JSONEncoder().encode(["id": message.id ?? "", "error": "unavailable"])
                }
                try Task.checkCancellation()
                try await connection.send(.string(String(decoding: reply, as: UTF8.self)))
            default: throw URLError(.badServerResponse)
            }
        }
    }
}
