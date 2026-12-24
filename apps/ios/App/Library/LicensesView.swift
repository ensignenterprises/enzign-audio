import EnzignCore
import SwiftUI

/** The app's privacy policy, updates and licenses, at the end of the More list. */
struct AboutSection: View {
    /** The public privacy policy, the same page the store listings link to. */
    static let privacyPolicy = URL(string: "https://ensignenterprises.com/apps/enzign-audio/privacy/")!

    var body: some View {
        Section("About") {
            Link(destination: Self.privacyPolicy) { Label("Privacy policy", systemImage: "hand.raised") }
            NavigationLink(value: LibraryRoute.updates) { Label("Updates", systemImage: "arrow.triangle.2.circlepath") }
            NavigationLink(value: LibraryRoute.licenses) { Label("Open-source licenses", systemImage: "doc.text") }
        }
    }
}

/** The open-source software in this app; each row opens its license text. */
struct LicensesView: View {
    var body: some View {
        List {
            Section {
                ForEach(LicenseDocument.allCases, id: \.self) { document in
                    NavigationLink(document.title) { LicenseTextView(document: document) }
                }
            } footer: {
                Text("Enzign Archive is open source under the Apache License 2.0. It includes the software credited here.")
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("Open-source licenses")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/** One license text, a paragraph per row, because some run to thousands of lines. */
private struct LicenseTextView: View {
    let document: LicenseDocument
    @State private var paragraphs: [String] = []

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                ForEach(Array(paragraphs.enumerated()), id: \.offset) { _, paragraph in
                    Text(paragraph).font(.footnote).foregroundStyle(Theme.ivory)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)
        }
        .background(Theme.background)
        .navigationTitle(document.title)
        .navigationBarTitleDisplayMode(.inline)
        .task { paragraphs = await Self.load(document) }
    }

    private nonisolated static func load(_ document: LicenseDocument) async -> [String] {
        let missing = "This text is missing from the app. Find it at github.com/ensignenterprises/enzign-audio."
        return LicenseDocument.paragraphs(document.text() ?? missing)
    }
}

extension LicenseDocument {
    func text(in bundle: Bundle = .main) -> String? {
        try? String(contentsOf: bundle.bundleURL.appending(path: file), encoding: .utf8)
    }
}
