import EnzignAPI
import EnzignCore
import SwiftUI

struct BookmarkBook: Identifiable {
    let id: String
}

private typealias Bookmark = Components.Schemas.SpokenBookmark

struct SpokenBookmarksView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @Environment(\.dismiss) private var dismiss
    @State private var bookmarks: [Bookmark] = []
    @State private var draft: Draft?
    @State private var loading = true
    @State private var message: String?
    let bookId: String

    var body: some View {
        NavigationStack {
            List {
                if playback.queue?.item.bookId == bookId {
                    Button {
                        guard let item = playback.queue?.item, item.bookId == bookId else { return }
                        draft = Draft(bookmark: Bookmark(id: UUID().uuidString, position: .init(
                            trackId: item.id, positionMs: playback.positionMs, label: "", note: ""
                        )))
                    } label: { Label("Add here", systemImage: "bookmark.fill") }
                }
                if loading { ProgressView() }
                if let message {
                    RetryRow(message: message) { Task { await load() } }
                } else if bookmarks.isEmpty && !loading {
                    Text("No bookmarks yet.").foregroundStyle(Theme.muted)
                }
                ForEach(bookmarks, id: \.id) { bookmark in
                    Button { Task { await jump(bookmark) } } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(bookmark.position.label.isEmpty ? "Bookmark" : bookmark.position.label)
                            Text(elapsedTime(bookmark.position.positionMs)).font(.caption.monospacedDigit())
                            if !bookmark.position.note.isEmpty { Text(bookmark.position.note).font(.caption) }
                        }
                        .foregroundStyle(Theme.ivory)
                    }
                    .swipeActions {
                        Button("Delete", role: .destructive) { Task { await delete(bookmark) } }
                        Button("Edit") { draft = Draft(bookmark: bookmark) }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .navigationTitle("Bookmarks")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        }
        .task(id: bookId) { await load() }
        .sheet(item: $draft) { draft in
            BookmarkEditor(draft: draft) { bookmark in
                _ = try await session.client.saveSpokenBookmark(
                    path: .init(bookId: bookId, bookmarkId: bookmark.id), body: .json(bookmark.position)
                ).noContent
                await load()
            }
        }
    }

    private func load() async {
        loading = true
        defer { loading = false }
        do {
            bookmarks = try await session.client.listSpokenBookmarks(path: .init(bookId: bookId)).ok.body.json.items
            message = nil
        } catch is CancellationError {
            return
        } catch {
            message = "Couldn’t load the bookmarks."
        }
    }

    private func delete(_ bookmark: Bookmark) async {
        do {
            _ = try await session.client.deleteSpokenBookmark(path: .init(bookId: bookId, bookmarkId: bookmark.id)).noContent
            await load()
        } catch {
            message = "Couldn’t delete the bookmark."
        }
    }

    private func jump(_ bookmark: Bookmark) async {
        let position = bookmark.position
        if let index = playback.queue?.items.firstIndex(where: { $0.bookId == bookId && $0.id == position.trackId }) {
            playback.jump(to: PlaybackCue(itemIndex: index, title: position.label, positionMs: position.positionMs))
            dismiss()
            return
        }
        do {
            let detail = try await session.client.getLibraryBook(path: .init(bookId: bookId)).ok.body.json
            guard let index = detail.parts.firstIndex(where: { $0.id == position.trackId }) else {
                message = "This part is unavailable."
                return
            }
            playback.playBook(detail, at: index, positionMs: position.positionMs)
            dismiss()
        } catch {
            message = "Couldn’t open the bookmarked part."
        }
    }
}

private struct Draft: Identifiable {
    var bookmark: Bookmark
    var id: String { bookmark.id }
}

private struct BookmarkEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State var draft: Draft
    @State private var saving = false
    @State private var failed = false
    let save: (Bookmark) async throws -> Void

    var body: some View {
        NavigationStack {
            Form {
                TextField("Label", text: $draft.bookmark.position.label)
                    .onChange(of: draft.bookmark.position.label) {
                        draft.bookmark.position.label = String(draft.bookmark.position.label.prefix(160))
                    }
                TextField("Note", text: $draft.bookmark.position.note, axis: .vertical)
                    .onChange(of: draft.bookmark.position.note) {
                        draft.bookmark.position.note = String(draft.bookmark.position.note.prefix(4096))
                    }
                if failed { Text("Couldn’t save the bookmark.").foregroundStyle(Theme.error) }
            }
            .navigationTitle("Bookmark")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        saving = true
                        Task {
                            defer { saving = false }
                            do {
                                try await save(draft.bookmark)
                                dismiss()
                            } catch {
                                failed = true
                            }
                        }
                    }
                    .disabled(saving)
                }
            }
        }
        .interactiveDismissDisabled(saving)
    }
}
