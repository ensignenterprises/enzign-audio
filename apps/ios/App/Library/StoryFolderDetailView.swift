import EnzignAPI
import EnzignCore
import SwiftUI

struct StoryFolderDetailView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let folder: LibraryStoryFolder
    @State private var detail: Components.Schemas.LibraryStoryFolderDetail?
    @State private var remote: [String: ServerProgress] = [:]
    @State private var loading = true
    @State private var failed = false
    @State private var query = ""

    var body: some View {
        List {
            if loading {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Theme.background)
            } else if failed {
                RetryRow(message: "Couldn’t load the story folder.") { Task { await load() } }
                    .listRowBackground(Theme.background)
            } else if let stories = detail?.stories {
                let positions = progress(for: stories)
                if let index = nextStoryIndex(positions) {
                    Button { play(stories, at: index) } label: {
                        Label("Continue: \(stories[index].book.title)", systemImage: "play.fill")
                    }
                    .buttonStyle(.borderedProminent)
                    .listRowBackground(Theme.background)
                }
                let visible = stories.enumerated().filter { $0.element.matchesStoryDetail(query) }
                if visible.isEmpty {
                    Text("No matching stories").foregroundStyle(Theme.muted).listRowBackground(Theme.background)
                }
                ForEach(visible, id: \.element.book.id) { index, story in
                    Button { play(stories, at: index) } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(story.book.title).foregroundStyle(Theme.ivory)
                                if let author = story.book.author ?? story.book.artist {
                                    Text(author).font(.caption).foregroundStyle(Theme.muted)
                                }
                            }
                            Spacer()
                            Text(status(positions[index])).font(.caption).foregroundStyle(Theme.muted)
                        }
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(Theme.background)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle(folder.name)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search stories and chapters")
        .task(id: folder) { await load() }
        .refreshable { await load() }
    }

    private func status(_ position: BookPosition?) -> String {
        guard let position else { return "Not started" }
        return position.finished ? "Finished" : "In progress"
    }

    private func progress(for stories: [LibraryBookDetail]) -> [BookPosition?] {
        let local = playback.savedPositions(books: stories.map(\.book.id))
        return stories.map { story in latestPosition(local: local[story.book.id], server: remote[story.book.id]) }
    }

    private func play(_ stories: [LibraryBookDetail], at index: Int) {
        let book = stories[index].book
        let positions = progress(for: stories).compactMap { $0 }
        playback.playStoryFolder(stories, at: index, positions: Dictionary(uniqueKeysWithValues: positions.map { ($0.bookId, $0) }))
        session.listened(ShelfEntry(book))
    }

    private func load() async {
        loading = true
        defer { loading = false }
        do {
            let result = try await session.client.getLibraryStoryFolder(
                path: .init(rootId: folder.rootId), query: .init(folder: folder.path)
            ).ok.body.json
            let ids = result.stories.map(\.book.id)
            let positions = try await session.storyProgress(ids)
            detail = result
            remote = positions
            failed = false
        } catch is CancellationError {
            return
        } catch {
            failed = true
        }
    }
}


extension LibrarySession {
    func storyProgress(_ ids: [String]) async throws -> [String: ServerProgress] {
        var positions: [String: ServerProgress] = [:]
        for start in stride(from: 0, to: ids.count, by: 100) {
            let batch = Array(ids[start..<min(start + 100, ids.count)])
            let page = try await client.listProgress(
                query: .init(state: .all, limit: batch.count, bookIds: batch)
            ).ok.body.json
            for position in page.items { positions[position.id] = position }
        }
        return positions
    }
}
