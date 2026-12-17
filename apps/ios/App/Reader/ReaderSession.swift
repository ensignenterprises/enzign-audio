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
    var failure: String?
    private var revision = 0
    private var saving = false
    private var dirty = false
    private(set) var conflict = false
    private var origin: ReaderOrigin?
    private var shelf: ReaderModel?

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
                guard let local = try model.store.document(id) else { throw ReaderImportError.invalidText }
                loaded = local
            case let .shared(book, client):
                let data = try await client.readerSource(book)
                let text = try await ReaderSource.extract(data, format: book.format.rawValue)
                let reading = try await client.getEbookReading(path: .init(ebookId: book.id)).ok.body.json
                revision = reading.revision
                loaded = try ReaderDocument(sharedTitle: book.title, data: text, reading: reading)
            }
            guard !Task.isCancelled else { return }
            position = loaded.book.position
            marks = loaded.book.marks ?? []
            document = loaded
        } catch {
            failure = error is ReaderImportError ? ReaderModel.message(error) : "Couldn’t open this book. Try again."
        }
    }

    func move(chapter: Int, block: Int) {
        guard let document, document.chapters.indices.contains(chapter) else { return }
        let next = ReaderPosition(chapter: chapter, block: block, percent: document.percentage(chapter: chapter, block: block))
        guard position != next else { return }
        position = next
        dirty = true
    }

    func mark(at block: Int) -> ReaderMark? {
        marks.first { $0.chapter == position.chapter && $0.item == block + 1 }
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

    func save() {
        guard let origin, let shelf, dirty, !saving, !conflict else { return }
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
        case let .shared(book, client):
            saving = true
            Task {
                defer { saving = false }
                // A scroll or annotation can arrive while the previous revision is in flight.
                while dirty {
                    dirty = false
                    let reading = SharedReading(revision: revision, chapter: position.chapter, item: position.block + 1,
                                                offset: 0, percent: position.percent, marks: marks)
                    do {
                        let saved = try await client.saveEbookReading(path: .init(ebookId: book.id), body: .json(reading)).ok.body.json
                        revision = saved.revision
                        failure = nil
                        shelf.failure = nil
                    } catch {
                        dirty = true
                        conflict = error.serverStatus == 409
                        failure = conflict ? "Another device changed this book. Your changes weren’t saved. Reopen to refresh." :
                            "Couldn’t save changes to the server. Check your connection and try again."
                        shelf.failure = failure
                        break
                    }
                }
            }
        }
    }
}
