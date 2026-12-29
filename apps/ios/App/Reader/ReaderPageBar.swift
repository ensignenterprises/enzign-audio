import EnzignCore
import SwiftUI

/** Page and chapter buttons below the page. The last chapter ends with marking the book finished. */
struct ReaderPageBar: View {
    let chapter: Int
    let chapters: Int
    let edges: ReaderChapterEdges
    let finished: Bool
    let open: (Int) -> Void
    let turn: (Bool) -> Void
    let finish: () -> Void

    var body: some View {
        HStack {
            Button("Previous chapter", systemImage: "backward.end") { open(chapter - 1) }
                .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).disabled(chapter == 0)
            Spacer()
            pageButton("Page up", image: "chevron.up", forward: false).disabled(chapter == 0 && edges.start)
            Spacer()
            pageButton("Page down", image: "chevron.down", forward: true).disabled(chapter + 1 == chapters && edges.end)
            Spacer()
            if chapter + 1 < chapters {
                Button("Next chapter", systemImage: "forward.end") { open(chapter + 1) }
                    .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            } else {
                Button("Mark finished", systemImage: "checkmark.circle", action: finish)
                    .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).disabled(finished)
            }
        }.padding(.horizontal, 12).padding(.vertical, 4)
    }

    private func pageButton(_ title: String, image: String, forward: Bool) -> some View {
        Button { turn(forward) } label: {
            Image(systemName: image).font(.title3)
                .frame(width: 64, height: 48)
                .contentShape(Rectangle())
                .overlay { RoundedRectangle(cornerRadius: 8).stroke(Theme.muted.opacity(0.6)) }
        }
        .accessibilityLabel(title)
    }
}
