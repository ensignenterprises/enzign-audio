import EnzignCore
import SwiftUI

/** Shows when the app and the server have drifted apart, and nothing otherwise. */
struct ServerFitNotice: View {
    let fit: ServerFit
    let owner: Bool

    var body: some View {
        if let message = fit.message(owner: owner) {
            VStack(alignment: .leading, spacing: 10) {
                Text(message).foregroundStyle(Theme.ivory)
                if fit == .serverTooOld, owner { NavigationLink("Update the server", value: LibraryRoute.updates) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(Theme.surfaceVariant, in: RoundedRectangle(cornerRadius: 12))
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
        }
    }
}
