import EnzignCore
import SwiftUI

/** A horizontal strip of covers that open their album or book. */
struct CoverStrip: View {
    let entries: [ShelfEntry]

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: 14) {
                ForEach(entries) { entry in
                    NavigationLink(value: entry) {
                        VStack(alignment: .leading, spacing: 6) {
                            CoverArt(title: entry.title, book: entry.isBook, item: entry.cover, edge: entry.isBook ? 104 / bookRatio : 140)
                                .frame(width: entry.isBook ? 104 : 140, height: entry.isBook ? 104 / bookRatio : 140)
                            Text(entry.title)
                                .font(.subheadline)
                                .foregroundStyle(Theme.ivory)
                                .lineLimit(2)
                            if let artist = entry.artist {
                                Text(artist).font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                            }
                        }
                        .frame(width: entry.isBook ? 104 : 140, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 20)
        }
    }
}

/** One album or book in a list. */
struct ShelfRow: View {
    let entry: ShelfEntry

    var body: some View {
        NavigationLink(value: entry) {
            HStack(spacing: 14) {
                CoverArt(title: entry.title, book: entry.isBook, item: entry.cover, edge: 56)
                    .frame(width: entry.isBook ? 44 : 56, height: 56)
                VStack(alignment: .leading, spacing: 3) {
                    Text(entry.title).foregroundStyle(Theme.ivory).lineLimit(2)
                    Text(subtitle).font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                }
            }
        }
        .listRowBackground(Theme.background)
    }

    private var subtitle: String {
        let count = entry.count > 0 ? "\(entry.count) \(entry.isBook ? (entry.count == 1 ? "part" : "parts") : (entry.count == 1 ? "track" : "tracks"))" : nil
        return [entry.artist, count].compactMap { $0 }.joined(separator: " · ")
    }
}

/** A paginated list of a shelf, loading more as the end comes into view. */
struct ShelfList: View {
    let shelf: Shelf
    var grouped = false

    var body: some View {
        List {
            if grouped {
                ForEach(StoriesView.shortcuts, id: \.route) { shortcut in
                    NavigationLink(value: shortcut.route) {
                        Label(shortcut.title, systemImage: shortcut.icon)
                    }
                    .listRowBackground(Theme.background)
                }
            }
            ForEach(grouped ? storyCards(shelf.entries) : shelf.entries) { ShelfRow(entry: $0) }
            ShelfFooter(shelf: shelf)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .refreshable { await shelf.reload() }
    }
}

/** The end of a shelf: loading, a retry, or nothing more to show. */
struct ShelfFooter: View {
    let shelf: Shelf

    var body: some View {
        Group {
            if shelf.failed {
                RetryRow(message: "Couldn’t load the library.") { Task { await shelf.loadMore() } }
            } else if shelf.next != nil {
                ProgressView()
                    .frame(maxWidth: .infinity)
                    .task(id: shelf.next) { await shelf.loadMore() }
            } else if shelf.entries.isEmpty {
                Text("Nothing here yet.").foregroundStyle(Theme.muted).frame(maxWidth: .infinity).padding()
            }
        }
        .listRowBackground(Theme.background)
        .listRowSeparator(.hidden)
    }
}

/** A serif section title that opens the full shelf. */
struct SectionLink: View {
    let title: String
    let route: LibraryRoute

    var body: some View {
        NavigationLink(value: route) {
            HStack(spacing: 4) {
                Text(title).font(Theme.serif(24)).foregroundStyle(Theme.ivory)
                Image(systemName: "chevron.right").font(.subheadline).foregroundStyle(Theme.muted)
            }
            .padding(.horizontal, 20)
            .padding(.top, 18)
            .padding(.bottom, 8)
        }
        .buttonStyle(.plain)
    }
}
