import EnzignCore
import SwiftUI

/** Shows when the app and the server have drifted apart, and nothing otherwise. */
struct ServerFitNotice: View {
    /** Where the install guide explains how to update a server. */
    static let updateGuide = URL(string: "https://github.com/ensignenterprises/enzign-audio/blob/main/deploy/README.md#update")!

    let fit: ServerFit
    let owner: Bool

    var body: some View {
        if let message = fit.message(owner: owner) {
            VStack(alignment: .leading, spacing: 10) {
                Text(message).foregroundStyle(Theme.ivory)
                if fit == .serverTooOld, owner { Link("How to update", destination: Self.updateGuide) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(Theme.surfaceVariant, in: RoundedRectangle(cornerRadius: 12))
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
        }
    }
}
