import SwiftUI

/// The signed-in account and sign-out.
struct SettingsView: View {
    @Environment(AppModel.self) private var appModel

    var body: some View {
        Form {
            if let config = appModel.session?.config {
                Section("Server") {
                    LabeledContent("Address", value: config.baseURL.absoluteString)
                    LabeledContent("Username", value: config.username)
                }
                if let downloads = appModel.session?.downloads {
                    DownloadSettingsSections(downloads: downloads)
                }
                if let assistant = appModel.session?.assistant {
                    Section {
                        LabeledContent("ChatGPT", value: assistant.status)
                        if let code = assistant.code {
                            Text(code)
                                .font(.title2.monospaced())
                                .textSelection(.enabled)
                        }
                        if assistant.enabled {
                            Button("Disconnect", role: .destructive) { assistant.disconnect() }
                        } else {
                            Button("Pair player") { assistant.pair() }
                        }
                    } header: {
                        Text("Assistants")
                    } footer: {
                        Text("Connect https://plinketmcp.4z.nu/mcp in ChatGPT. A paired assistant can search your library, read your queue and control playback through Plinket’s relay while the app is running. Keep pairing codes out of chat.")
                    }
                }
                Section {
                    Button("Sign Out", role: .destructive) {
                        Task { await appModel.signOut() }
                    }
                }
            } else {
                Text("Not signed in.")
                    .foregroundStyle(.secondary)
            }
            #if os(iOS)
            // macOS has About Plinket in the app menu instead.
            Section {
                NavigationLink("About Plinket") {
                    AboutView()
                }
            }
            #endif
        }
        .formStyle(.grouped)
        .navigationTitle("Settings")
    }
}
