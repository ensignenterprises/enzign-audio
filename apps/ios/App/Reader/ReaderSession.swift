import EnzignAPI
import EnzignCore
import Foundation
import Observation

/** One open book. Shared text lives only in memory and progress belongs to the paired profile. */
@MainActor
@Observable
final class ReaderSession {
    private(set) var document: ReaderDocument?
    private(set) var marks: [ReaderMark] = []
    private(set) var position = ReaderPosition()
    private(set) var percent = 0
    var failure: String?
    private var revision = 0
    private var saver: SharedPlaceSaver?
    private var saving = false
    private var dirty = false
    private(set) var conflict = false
    private(set) var origin: ReaderOrigin?
    private(set) var shelf: ReaderModel?

    func open(_ source: ReaderOrigin, model: ReaderModel) async {
        guard document == nil else { return }
        origin = source
        shelf = model
        failure = nil
        model.failure = nil
        do {
            let loaded: ReaderDocument
            switch source {
            case let .local(id):
                let store = model.store
                guard let local = try await Task.detached(priority: .userInitiated, operation: { try store.document(id) }).value
                else { throw ReaderImportError.invalidText }
                loaded = local
            case let .shared(book, client, unsent):
                let data = try await client.readerSource(book)
                let text = try await ReaderSource.extract(data, format: book.format.rawValue)
                let reading = try await client.settledPlace(in: book, unsent: unsent)
                revision = reading.revision
                saver = SharedPlaceSaver(client: client, book: book, unsent: unsent)
                loaded = try await Task.detached(priority: .userInitiated) {
                    try ReaderDocument(sharedTitle: book.title, data: text, reading: reading)
                }.value
            }
            guard !Task.isCancelled else { return }
            position = loaded.words.position(loaded.book.position)
            percent = position.percent
            marks = loaded.book.marks ?? []
            document = loaded
        } catch {
            failure = error is ReaderImportError ? ReaderModel.message(error) : "Couldn’t open this book. Try again."
        }
    }

    func move(to next: ReaderPosition) {
        guard position != next else { return }
        position = next
        if percent != next.percent { percent = next.percent }
        dirty = true
    }

    func opened() {
        dirty = true
        save()
    }

    func mark(chapter: Int, block: Int) -> ReaderMark? {
        marks.first { $0.chapter == chapter && $0.item == block + 1 }
    }

    func annotate(_ mark: ReaderMark, remove: Bool = false) {
        if let index = marks.firstIndex(where: { $0.chapter == mark.chapter && $0.item == mark.item }) {
            if remove { marks.remove(at: index) } else { marks[index] = mark }
        } else if !remove {
            guard marks.count < 100 else {
                failure = "This book has 100 highlights. Remove one to add another."
                return
            }
            marks.append(mark)
        }
        dirty = true
        save()
    }

    private var place: SharedReading {
        SharedReading(revision: revision, chapter: position.chapter, item: position.block + 1,
                      offset: position.offset, percent: position.percent, marks: marks)
    }

    func save() {
        guard let origin, let shelf, dirty else { return }
        // Kept first, because another save may be on its way when the reader closes.
        if case let .shared(book, _, unsent) = origin { unsent.keep(place, in: book) }
        guard !saving, !conflict else { return }
        switch origin {
        case let .local(id):
            do {
                try shelf.store.savePosition(position, book: id, marks: marks)
                dirty = false
                failure = nil
            } catch {
                failure = "Couldn’t save your changes on this device."
                shelf.failure = failure
            }
        case .shared:
            guard let saver else { return }
            saving = true
            Task {
                defer { saving = false }
                // A scroll or annotation can arrive while the previous revision is in flight.
                while dirty {
                    dirty = false
                    do {
                        revision = try await saver.save(place).revision
                        failure = nil
                        shelf.failure = nil
                    } catch {
                        dirty = true
                        conflict = error.serverStatus == 409
                        failure = conflict ? "Another device changed this book. Reopen it to go on from the furthest place." :
                            "Your place is kept on this device until the server answers."
                        shelf.failure = failure
                        break
                    }
                }
            }
        }
    }
}
