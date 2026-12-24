import AVFoundation
import EnzignCore

/**
 * Ties each playing item to one version of its file, and knows which bytes of
 * it are on this device. A track can be open twice, as on repeat, so this goes
 * by item and not by track. Used only on the media loader's queue.
 */
final class SavedTracks {
    /** Asks the server whether it still has a version: nil when it can't be reached. */
    typealias Check = (_ path: String, _ tag: String, _ answer: @escaping (Bool?) -> Void) -> Void

    enum Opened {
        /** Nothing has arrived for this item yet. */
        case new
        case version(TrackVersion)
        /** A live conversion. A copy that was finished meanwhile is another file. */
        case live
        /** The file changed, so this item can't go on. */
        case changed
    }

    private final class Item {
        var opened = Opened.new
        /** The saved version was confirmed or ruled out. */
        var confirmed = false
    }

    private let audio: SavedAudio?
    private let items = NSMapTable<AVAssetResourceLoader, Item>.weakToStrongObjects()
    /** What waits for the server's answer about a track. */
    private var waiting: [String: [(Bool?) -> Void]] = [:]
    /** Pieces arriving for the playing track and the next one. */
    private var collectors: [(path: String, version: TrackVersion, pieces: PieceCollector)] = []

    init(_ audio: SavedAudio?) { self.audio = audio }

    func opened(_ owner: AVAssetResourceLoader) -> Opened { item(owner).opened }

    func version(_ owner: AVAssetResourceLoader) -> TrackVersion? {
        if case let .version(version) = item(owner).opened { return version }
        return nil
    }

    /**
     * Before an item's first bytes: picks the saved version if the server still
     * has it. Returns false when [next] doesn't have to wait for that.
     */
    func confirm(_ path: String, for owner: AVAssetResourceLoader, check: Check, then next: @escaping () -> Void) -> Bool {
        let item = item(owner)
        guard !item.confirmed, case .new = item.opened else { return false }
        let decide = { (saved: TrackVersion?) in
            item.confirmed = true
            if case .new = item.opened, let saved { item.opened = .version(saved) }
        }
        return ask(path, check: check) { saved, waited in
            decide(saved)
            if waited { next() }
        }
    }

    /** Whether most of the track is here and current, so that it needs no download of its own. */
    func isMostlySaved(_ path: String, check: Check, then next: @escaping (Bool) -> Void) {
        _ = ask(path, check: check) { saved, _ in
            next(saved.map { self.audio?.track(path).isMostlySaved($0) ?? false } ?? false)
        }
    }

    /** Answers with the saved version if it can be played. Returns whether the answer comes later. */
    private func ask(_ path: String, check: Check, answer: @escaping (_ saved: TrackVersion?, _ waited: Bool) -> Void) -> Bool {
        guard let track = audio?.track(path), let saved = track.version else {
            answer(nil, false)
            return false
        }
        if track.recentlyChecked {
            answer(saved, false)
            return false
        }
        // Offline, what is here can play. The rest fails by itself.
        waiting[path, default: []].append { current in answer(current == false ? nil : saved, true) }
        guard waiting[path]?.count == 1 else { return true }
        check(path, saved.tag) { current in
            if current == true { track.checked() }
            if current == false, track.version == saved { track.forget() }
            let ready = self.waiting.removeValue(forKey: path) ?? []
            ready.forEach { $0(current) }
        }
        return true
    }

    /**
     * Ties an item to the version of a response. False when the item already
     * plays another one, and then it can never go on.
     */
    func follow(_ version: TrackVersion?, _ path: String, for owner: AVAssetResourceLoader) -> Bool {
        let item = item(owner)
        switch item.opened {
        case .changed:
            return false
        case let .version(playing):
            guard version != playing else { return true }
            item.opened = .changed
            // Another item may have started to save the new one.
            if let track = audio?.track(path), track.version == playing { track.forget() }
            return false
        case .live:
            if version != nil { item.opened = .changed }
            return version == nil
        case .new:
            item.opened = version.map { .version($0) } ?? .live
            return true
        }
    }

    /** The server is sending this version, so start or go on saving it. */
    func sending(_ version: TrackVersion, _ path: String) { audio?.track(path).begin(version) }

    func read(_ version: TrackVersion, _ path: String, from offset: Int64) -> Data? {
        audio?.track(path).read(version, from: offset)
    }

    /** Where a request from [offset] should stop, because what follows is here or it needs no more. */
    func end(_ version: TrackVersion, _ path: String, from offset: Int64, wanted: Int64?) -> Int64 {
        let missing = audio?.track(path).missingUntil(version, from: offset) ?? version.length
        return min(missing, wanted ?? version.length)
    }

    /** Saves bytes of a version as they arrive. */
    func received(_ data: Data, at offset: Int64, of version: TrackVersion?, _ path: String) {
        guard let audio, let version, !version.tag.isEmpty else { return }
        var collector = (path: path, version: version, pieces: PieceCollector(track: audio.track(path), version: version))
        if let known = collectors.firstIndex(where: { $0.path == path && $0.version == version }) {
            collector = collectors.remove(at: known)
        }
        collector.pieces.add(data, at: offset)
        collectors.append(collector)
        if collectors.count > 2 { collectors.removeFirst() }
    }

    private func item(_ owner: AVAssetResourceLoader) -> Item {
        if let known = items.object(forKey: owner) { return known }
        let item = Item()
        items.setObject(item, forKey: owner)
        return item
    }
}
