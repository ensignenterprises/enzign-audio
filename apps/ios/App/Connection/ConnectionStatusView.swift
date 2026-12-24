import EnzignCore
import SwiftUI

/**
 * How this device reaches the paired server: home Wi-Fi or the tunnel, and
 * when each last worked or failed and why, so a failure away from home can
 * be explained (ADR 0015).
 */
struct ConnectionStatusView: View {
    let routes: ServerRoutes
    @AppStorage(AwayQuality.originalKey) private var original = false

    var body: some View {
        Section("Connection") {
            if routes.status.hasAway {
                Toggle(isOn: Binding(get: { !original }, set: { original = !$0 })) {
                    Text("Save data away from home")
                    Text("Lossless songs arrive as 256 kbps AAC when the server has a copy ready. At home you always hear the original.")
                }
            }
            TimelineView(.periodic(from: .now, by: 2)) { _ in
                let status = routes.status
                VStack(alignment: .leading, spacing: 8) {
                    Label(using(status), systemImage: status.route == .away ? "globe" : "wifi")
                    if !status.hasAway {
                        Text("Away from home: not set up. This pairing works on home Wi-Fi only; pair again with a code made without -home-only.")
                            .font(.caption)
                            .foregroundStyle(Theme.muted)
                    }
                    if status.hasHome { row("Home Wi-Fi", status.home) }
                    if status.hasAway { row("Away (tunnel)", status.away) }
                }
            }
        }
    }

    private func using(_ status: ConnectionStatus) -> String {
        switch status.route {
        case .home: "Using home Wi-Fi"
        case .away: "Using the tunnel"
        case nil: "Chooses a route on the next request"
        }
    }

    private func row(_ title: String, _ health: RouteHealth) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).foregroundStyle(Theme.ivory)
            Text("Last worked: \(time(health.lastWorked))")
                .font(.caption).foregroundStyle(Theme.muted)
            if let failure = health.failure {
                Text("Last failed: \(time(health.lastFailed)), \(failure)")
                    .font(.caption).foregroundStyle(Theme.error)
            }
        }
    }

    private func time(_ date: Date?) -> String {
        date.map { $0.formatted(date: .abbreviated, time: .standard) } ?? "never"
    }
}
