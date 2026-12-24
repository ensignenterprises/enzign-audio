import EnzignCore
import SwiftUI

/** Everything kept on this device, which opens and plays without a connection. */
struct DownloadsView: View {
    let downloads: Downloads
    @State private var removing: SavedCollection?

    var body: some View {
        List {
            Section { summary }
            Section {
                Toggle("Download on mobile data", isOn: Binding(
                    get: { downloads.library.mobileData },
                    set: { allowed in Task { await downloads.useMobileData(allowed) } }
                ))
            }
            Section {
                ForEach(downloads.library.collections) { collection in
                    NavigationLink(value: route(collection)) { row(collection) }
                        .swipeActions {
                            Button("Remove", systemImage: "trash") { removing = collection }.tint(.red)
                        }
                        .contextMenu {
                            Button("Remove download", systemImage: "trash", role: .destructive) { removing = collection }
                        }
                }
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("Downloads")
        .removeDownload(
            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
            unfinished: removing.flatMap { downloads.library.progress($0.id) }?.finished == false
        ) { [removing = removing] in
            if let removing { await downloads.remove(removing.id) }
        }
    }

    @ViewBuilder
    private var summary: some View {
        if downloads.library.collections.isEmpty {
            Text("Open an album, story or playlist and choose Download to keep it on this device.").foregroundStyle(Theme.muted)
        } else {
            Text("\(Self.size(downloads.library.bytes)) on this device. Plays without a connection.").foregroundStyle(Theme.muted)
        }
        if let hold = downloads.hold {
            Text(hold.message)
        } else if let current = downloads.current {
            Text("Downloading \(current.title), \(Self.size(downloads.received)). Keep the app open or play something.")
        }
    }

    private func row(_ collection: SavedCollection) -> some View {
        let progress = downloads.library.progress(collection.id)
        return HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text(collection.title).foregroundStyle(Theme.ivory).lineLimit(2)
                Text([collection.artist, progress?.label].compactMap { $0 }.joined(separator: " · "))
                    .font(.caption).foregroundStyle(Theme.muted)
            }
            Spacer()
            Text(Self.size(progress?.bytes ?? 0)).font(.caption).foregroundStyle(Theme.muted)
        }
    }

    private func route(_ collection: SavedCollection) -> LibraryRoute {
        if collection.kind == .playlist { return .playlist(collection.itemId, collection.title) }
        return .collection(ShelfEntry(
            id: collection.itemId, title: collection.title, artist: collection.artist, isBook: collection.kind == .book
        ))
    }

    private static func size(_ bytes: Int64) -> String { bytes.formatted(.byteCount(style: .file)) }
}
