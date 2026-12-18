import EnzignAPI
import EnzignCore
import SwiftUI

struct StoryGroupsView: View {
    @Environment(LibrarySession.self) private var session
    let credit: StoryCredit

    var body: some View {
        let shelf = session.books
        let groups = credit.groups(shelf.entries)
        List {
            ForEach(groups) { group in
                NavigationLink(value: LibraryRoute.storyGroup(credit, group.id, group.label)) {
                    HStack {
                        Text(group.label).foregroundStyle(Theme.ivory)
                        Spacer()
                        Text(storyCards(group.entries).count.formatted()).foregroundStyle(Theme.muted)
                    }
                }
                .listRowBackground(Theme.background)
            }
            StoryGroupStatus(shelf: shelf, emptyMessage: groups.isEmpty ? "No matching credits in this library." : nil)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle(credit.rawValue)
        .task(id: shelf.next) { if !shelf.failed { await shelf.loadMore() } }
    }
}

struct StoryGroupView: View {
    @Environment(LibrarySession.self) private var session
    let credit: StoryCredit
    let id: String
    let name: String

    var body: some View {
        let shelf = session.books
        let entries = credit.groups(shelf.entries).first { $0.id == id }?.entries ?? []
        StoryGroupList(shelf: shelf, entries: entries, name: name, series: credit == .series)
    }
}

struct StoryAuthorView: View {
    @Environment(LibrarySession.self) private var session
    @State private var book: ShelfEntry?
    @State private var failed = false
    let bookId: String
    let name: String

    var body: some View {
        Group {
            if let book {
                let id = book.artist?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let group = StoryCredit.authors.groups(session.books.entries).first { $0.id == id }
                StoryGroupList(shelf: session.books, entries: group?.entries ?? [book], name: group?.label ?? book.artist ?? book.title)
            } else if failed {
                RetryRow(message: "Couldn’t load this story.") { Task { await load() } }.navigationTitle(name)
            } else {
                ProgressView().navigationTitle(name)
            }
        }
        .task(id: bookId) { await load() }
    }

    private func load() async {
        failed = false
        do {
            let detail = try await session.client.getLibraryBook(path: .init(bookId: bookId)).ok.body.json
            book = ShelfEntry(detail.book)
        } catch is CancellationError {
            return
        } catch {
            failed = true
        }
    }
}

private struct StoryGroupList: View {
    let shelf: Shelf
    let entries: [ShelfEntry]
    let name: String
    var series = false
    @State private var query = ""

    var body: some View {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let visible = entries.filter { entry in
            term.isEmpty || [entry.title, entry.artist, entry.narrator, entry.series, entry.folder?.name].compactMap { $0 }
                .contains { $0.localizedCaseInsensitiveContains(term) }
        }
        List {
            if series, shelf.next == nil, !shelf.failed, !entries.isEmpty {
                SeriesPlayButton(entries: entries)
                    .listRowBackground(Theme.background)
            }
            ForEach(storyCards(visible)) { ShelfRow(entry: $0) }
            StoryGroupStatus(shelf: shelf, emptyMessage: visible.isEmpty ? "No matching stories." : nil)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle(name)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search stories")
        .task(id: shelf.next) { if !shelf.failed { await shelf.loadMore() } }
    }
}

private struct StoryGroupStatus: View {
    let shelf: Shelf
    let emptyMessage: String?

    var body: some View {
        Group {
            if shelf.failed {
                RetryRow(message: "Couldn’t load the stories.") { Task { await shelf.loadMore() } }
            } else if shelf.next != nil {
                ProgressView()
            } else if let emptyMessage {
                Text(emptyMessage).foregroundStyle(Theme.muted)
            }
        }
        .listRowBackground(Theme.background)
    }
}
