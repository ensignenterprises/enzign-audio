import Accessibility
import EnzignAPI
import SwiftUI

struct QuickAudioBookmark: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @State private var saving = false
    @State private var message: String?
    @State private var succeeded = false
    var minimumHeight: CGFloat = 32

    var body: some View {
        if let item = playback.queue?.item, item.bookId != nil {
            VStack(spacing: 4) {
                Button {
                    let source = session.connection
                    guard let target = playback.bookmarkTarget(for: source) else { return }
                    let client = session.client
                    saving = true
                    message = nil
                    Task {
                        defer { saving = false }
                        let saved: Bool
                        do {
                            _ = try await client.saveSpokenBookmark(
                                path: .init(bookId: target.bookId, bookmarkId: UUID().uuidString),
                                body: .json(.init(trackId: target.trackId, positionMs: target.positionMs, label: "", note: ""))
                            ).noContent
                            saved = true
                        } catch {
                            saved = false
                        }
                        guard playback.bookmarkTarget(for: source)?.trackId == target.trackId else { return }
                        succeeded = saved
                        message = saved ? "Bookmark saved." : "Couldn’t save the bookmark."
                        if let message { AccessibilityNotification.Announcement(message).post() }
                    }
                } label: {
                    Label("Bookmark here", systemImage: "bookmark.fill").frame(minHeight: minimumHeight)
                }
                .buttonStyle(.bordered)
                .disabled(saving)
                if let message {
                    Text(message).font(.caption).foregroundStyle(succeeded ? Theme.muted : Theme.error)
                }
            }
            .onChange(of: item.id) { message = nil }
        }
    }
}
