import EnzignCore
import SwiftUI

struct UploadRow: View {
    let item: UploadItem
    let onDevice: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(item.source.name).lineLimit(1)
                Spacer()
                switch item.state {
                case .done:
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.gold)
                        .accessibilityLabel(onDevice ? "Added" : "Uploaded")
                case .refused, .failed:
                    Image(systemName: "exclamationmark.triangle").foregroundStyle(Theme.error)
                        .accessibilityLabel(onDevice ? "Not added" : "Upload failed")
                case .waiting, .sending: EmptyView()
                }
            }
            switch item.state {
            case .waiting: ProgressView(value: 0)
            case let .sending(sent): ProgressView(value: min(1, Double(sent) / Double(max(item.source.size, 1))))
            case .done(existing: false): EmptyView()
            case .done(existing: true): Text("Already in your library").font(.caption).foregroundStyle(Theme.muted)
            case .refused: Text("Unsupported file type or size.").font(.caption).foregroundStyle(Theme.error)
            case let .failed(detail):
                Text(detail ?? (onDevice ? "Couldn’t add this file." : "Upload failed."))
                    .font(.caption).foregroundStyle(Theme.error)
            }
        }
    }
}

/** Where the whole queue is, with the ways to stop it or go on. */
struct UploadProgress: View {
    let uploads: UploadsModel

    var body: some View {
        let counts = uploads.counts
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(counts.summary(onDevice: uploads.onDevice)).font(.headline).foregroundStyle(Theme.ivory)
                Spacer()
                if uploads.noSpace { Button("Try again") { uploads.start() } }
                if counts.busy {
                    Button("Stop", role: .destructive) { uploads.stop() }
                } else {
                    Button("Clear") { uploads.clearFinished() }
                }
            }
            .buttonStyle(.borderless)
            if counts.busy { ProgressView(value: Double(counts.finished), total: Double(counts.total)) }
            if uploads.noSpace {
                Text("There isn’t enough free space on this device. Make some room, then try again.").foregroundStyle(Theme.error)
            } else if counts.busy, uploads.onDevice {
                Text("Keep the app open until it’s done. If it closes, adding goes on the next time you open it.")
                    .foregroundStyle(Theme.muted)
            }
        }
        .font(.subheadline)
    }
}
