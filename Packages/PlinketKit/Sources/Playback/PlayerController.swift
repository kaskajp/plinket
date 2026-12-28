import Foundation
import Observation
import Subsonic

/// A song that could not be played.
public struct PlaybackError: Error, Sendable, Equatable {
    public let songTitle: String
    public let message: String
}

/// The player: owns the queue, drives the engine and keeps both in step.
@MainActor
@Observable
public final class PlayerController {
    /// Past this position, "previous" restarts the current song instead of going back.
    public static let restartThreshold: TimeInterval = 3

    public private(set) var queue = PlayQueue<Song>()
    /// Whether playback is wanted; the engine may still be buffering.
    public private(set) var isPlaying = false
    public private(set) var isBuffering = false
    public private(set) var position: TimeInterval = 0
    /// The most recent song that could not be played; cleared when another song starts.
    public private(set) var error: PlaybackError?
    private var mediaDuration: TimeInterval?

    @ObservationIgnored private let engine: any PlaybackEngine
    @ObservationIgnored private let streamURL: @MainActor (Song) -> URL
    @ObservationIgnored private let localURL: @MainActor (Song) -> URL?
    @ObservationIgnored private let scrobbler: Scrobbler?
    @ObservationIgnored private let queueStore: QueueStore?
    @ObservationIgnored private var loadedItem: PlaybackItem?
    @ObservationIgnored private var preloadedItem: PlaybackItem?
    @ObservationIgnored private var streamWatch: Task<Void, Never>?
    @ObservationIgnored private var retryPosition: TimeInterval?
    @ObservationIgnored private var needsStartReport = false
    @ObservationIgnored private var hasLoadFailure = false
    @ObservationIgnored private var consecutiveFailures = 0

    public init(
        engine: any PlaybackEngine,
        streamURL: @escaping @MainActor (Song) -> URL,
        localURL: @escaping @MainActor (Song) -> URL? = { _ in nil },
        scrobbler: Scrobbler? = nil,
        queueStore: QueueStore? = nil
    ) {
        self.engine = engine
        self.streamURL = streamURL
        self.localURL = localURL
        self.scrobbler = scrobbler
        self.queueStore = queueStore
        engine.onEvent = { [weak self] event in self?.handle(event) }
    }

    public convenience init(
        client: SubsonicClient, scrobbler: Scrobbler?, queueStore: QueueStore?,
        localURL: @escaping @MainActor (Song) -> URL? = { _ in nil }
    ) {
        self.init(
            engine: QueuePlayerEngine(),
            streamURL: { client.streamURL(songID: $0.id) },
            localURL: localURL,
            scrobbler: scrobbler,
            queueStore: queueStore
        )
    }

    public var currentSong: Song? { queue.current }
    public var currentIndex: Int? { queue.currentIndex }
    public var entries: [PlayQueue<Song>.Entry] { queue.entries }
    public var repeatMode: RepeatMode { queue.repeatMode }
    public var isShuffled: Bool { queue.isShuffled }

    /// The media's own duration once known, otherwise the server's metadata.
    public var duration: TimeInterval? {
        mediaDuration ?? queue.current?.duration.map(TimeInterval.init)
    }

    // MARK: - Starting playback

    public func play(songs: [Song], startingAt startIndex: Int = 0) {
        guard !songs.isEmpty else { return }
        queue.replace(with: songs, startingAt: startIndex)
        startCurrentEntry(at: 0, playing: true)
    }

    /// Plays `songs` in random order, starting from a random song.
    public func shuffle(songs: [Song]) {
        guard let startIndex = songs.indices.randomElement() else { return }
        queue.replace(with: songs, startingAt: startIndex)
        queue.setShuffle(true)
        startCurrentEntry(at: 0, playing: true)
    }

    /// Loads the queue saved by the previous launch, paused where it was left. Does nothing once something is queued.
    public func restoreSavedQueue() async {
        guard let saved = await queueStore?.load(), queue.isEmpty else { return }
        queue = saved.queue
        startCurrentEntry(at: saved.position, playing: false)
    }

    /// Writes the queue now instead of after the usual delay, e.g. when the app moves to the background.
    public func saveQueue() async {
        await queueStore?.flush()
    }

    /// Stops playback for good, e.g. on sign-out.
    public func shutDown() {
        isBuffering = false
        isPlaying = false
        engine.stop()
        cancelStreamWatch()
        loadedItem = nil
        preloadedItem = nil
    }

    // MARK: - Transport

    public func play() {
        guard queue.currentEntry != nil else { return }
        if hasLoadFailure {
            startCurrentEntry(at: position, playing: true)
            return
        }
        isPlaying = true
        engine.play()
        if streamWatch == nil { watchStream() }
        reportStartIfNeeded()
    }

    public func pause() {
        cancelStreamWatch()
        isPlaying = false
        isBuffering = false
        engine.pause()
        saveState()
    }

    public func togglePlayPause() {
        if isPlaying {
            pause()
        } else {
            play()
        }
    }

    public func next() {
        guard queue.skipForward() != nil else { return }
        startCurrentEntry(at: 0, playing: isPlaying)
    }

    /// Restarts the current song once past ``restartThreshold``, otherwise goes to the previous song.
    public func previous() {
        guard position <= Self.restartThreshold, queue.skipBackward() != nil else {
            seek(to: 0)
            return
        }
        startCurrentEntry(at: 0, playing: isPlaying)
    }

    public func seek(to newPosition: TimeInterval) {
        guard queue.currentEntry != nil else { return }
        position = min(max(newPosition, 0), duration ?? .greatestFiniteMagnitude)
        engine.seek(to: position)
        watchStream()
        saveState()
    }

    public func setRepeat(_ mode: RepeatMode) {
        queue.repeatMode = mode
        queueDidChange()
    }

    public func setShuffle(_ isEnabled: Bool) {
        queue.setShuffle(isEnabled)
        queueDidChange()
    }

    public func toggleShuffle() {
        setShuffle(!queue.isShuffled)
    }

    // MARK: - Editing the queue

    public func playNext(_ songs: [Song]) {
        insert { $0.playNext(songs) }
    }

    public func addToQueue(_ songs: [Song]) {
        insert { $0.append(songs) }
    }

    /// Reorders entries with `List.onMove` semantics; the current song keeps playing.
    public func move(fromOffsets offsets: IndexSet, toOffset destination: Int) {
        queue.move(fromOffsets: offsets, toOffset: destination)
        queueDidChange()
    }

    /// Removes entries; removing the current one moves on to the song that followed it.
    public func remove(atOffsets offsets: IndexSet) {
        let previousEntryID = queue.currentEntry?.id
        queue.remove(atOffsets: offsets)
        guard queue.currentEntry?.id == previousEntryID else {
            startCurrentEntry(at: 0, playing: isPlaying)
            return
        }
        queueDidChange()
    }

    public func jump(to index: Int) {
        guard queue.jump(to: index) != nil else { return }
        startCurrentEntry(at: 0, playing: true)
    }

    // MARK: - Private

    private func insert(_ change: (inout PlayQueue<Song>) -> Void) {
        let wasEmpty = queue.isEmpty
        change(&queue)
        guard wasEmpty else {
            queueDidChange()
            return
        }
        startCurrentEntry(at: 0, playing: true)
    }

    private func startCurrentEntry(at startPosition: TimeInterval, playing shouldPlay: Bool) {
        cancelStreamWatch()
        retryPosition = nil
        error = nil
        consecutiveFailures = 0
        hasLoadFailure = false
        mediaDuration = nil
        position = startPosition
        isBuffering = false
        guard let entry = queue.currentEntry else {
            shutDown()
            saveState()
            return
        }
        let nextEntry = queue.peekNextEntry()
        let item = playbackItem(for: entry)
        loadedItem = item
        preloadedItem = nextEntry.map(playbackItem(for:))
        isPlaying = shouldPlay
        engine.load(item, startingAt: startPosition, next: preloadedItem)
        needsStartReport = true
        if shouldPlay {
            play()
        } else {
            isPlaying = false
            engine.pause()
        }
        saveState()
    }

    private func queueDidChange() {
        preloadNextEntry()
        saveState()
    }

    private func preloadNextEntry() {
        let nextEntry = queue.peekNextEntry()
        guard nextEntry?.id != preloadedItem?.id else { return }
        preloadedItem = nextEntry.map(playbackItem(for:))
        engine.preload(next: preloadedItem)
    }

    private func playbackItem(for entry: PlayQueue<Song>.Entry) -> PlaybackItem {
        if let url = localURL(entry.item) {
            return PlaybackItem(id: entry.id, url: url)
        }
        return PlaybackItem(id: entry.id, url: streamURL(entry.item), contentType: entry.item.contentType)
    }

    private func reportStartIfNeeded() {
        guard needsStartReport, isPlaying, let song = queue.current else { return }
        needsStartReport = false
        scrobbler?.trackStarted(songID: song.id, durationSeconds: song.duration.map(TimeInterval.init))
    }

    private func saveState() {
        queueStore?.save(SavedPlayback(queue: queue, position: position))
    }

    private func cancelStreamWatch() {
        streamWatch?.cancel()
        streamWatch = nil
    }

    private func watchStream() {
        cancelStreamWatch()
        guard isPlaying, loadedItem?.url.isFileURL == false else { return }
        streamWatch = Task { [weak self, position] in
            var previous = position
            while !Task.isCancelled {
                do {
                    try await Task.sleep(for: .seconds(10))
                } catch {
                    return
                }
                guard !Task.isCancelled, let self else { return }
                self.checkStreamProgress(since: previous)
                previous = self.position
            }
        }
    }

    func checkStreamProgress(since previous: TimeInterval) {
        guard streamWatch != nil, position <= previous, let item = loadedItem else { return }
        handleStreamInterruption(of: item.id, message: String(localized: "The stream stalled. Press Play to retry."))
    }

    private func handleStreamInterruption(of entryID: UUID, message: String) {
        guard entryID == loadedItem?.id, let entry = queue.currentEntry else { return }
        guard isPlaying, retryPosition == nil else {
            handleFailure(of: entryID, message: message)
            return
        }
        retryPosition = position
        let item = playbackItem(for: entry)
        loadedItem = item
        engine.load(item, startingAt: position, next: preloadedItem)
        engine.play()
        watchStream()
    }

    // MARK: - Engine events

    private func handle(_ event: PlaybackEngineEvent) {
        switch event {
        case .bufferingChanged(let entryID, let isBuffering):
            guard entryID == loadedItem?.id else { return }
            self.isBuffering = isPlaying && !hasLoadFailure && isBuffering
        case .progressed(let newPosition, let newDuration):
            handleProgress(position: newPosition, duration: newDuration)
        case .advanced(let entryID):
            handleAdvance(to: entryID)
        case .reachedEnd:
            handleEndOfItem()
        case .streamInterrupted(let entryID, let message):
            handleStreamInterruption(of: entryID, message: message)
        case .failed(let entryID, let message):
            handleFailure(of: entryID, message: message)
        }
    }

    private func handleProgress(position newPosition: TimeInterval, duration newDuration: TimeInterval?) {
        if let retryPosition, newPosition >= retryPosition + 1 {
            self.retryPosition = nil
        }
        position = newPosition
        mediaDuration = newDuration
        scrobbler?.positionChanged(to: newPosition)
        saveState()
    }

    /// The engine already moved on to the preloaded entry, so only the queue needs to catch up.
    private func handleAdvance(to entryID: UUID) {
        queue.advance()
        guard queue.currentEntry?.id == entryID, preloadedItem?.id == entryID else {
            startCurrentEntry(at: 0, playing: isPlaying)
            return
        }
        loadedItem = preloadedItem
        isBuffering = false
        preloadedItem = nil
        retryPosition = nil
        error = nil
        consecutiveFailures = 0
        mediaDuration = nil
        position = 0
        needsStartReport = true
        watchStream()
        reportStartIfNeeded()
        queueDidChange()
    }

    /// Nothing was preloaded, which normally means the queue ended; that stops on the last song, rewound.
    private func handleEndOfItem() {
        let hasNextEntry = queue.advance() != nil
        startCurrentEntry(at: 0, playing: hasNextEntry)
    }

    /// Skips past unplayable songs while playing, giving up after every entry has failed in a row.
    private func handleFailure(of entryID: UUID, message: String) {
        guard entryID == loadedItem?.id, let song = queue.current else { return }
        let failure = PlaybackError(songTitle: song.title, message: message)
        let failureCount = consecutiveFailures + 1
        let canSkip = isPlaying && retryPosition == nil && failureCount < queue.entries.count && queue.skipForward() != nil
        if canSkip {
            startCurrentEntry(at: 0, playing: true)
        } else {
            pause()
            hasLoadFailure = true
        }
        error = failure
        consecutiveFailures = failureCount
    }
}
