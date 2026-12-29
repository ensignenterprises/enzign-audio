import EnzignCore
import SwiftUI

/** Page and chapter buttons below the page. The last chapter ends with marking the book finished. */
struct ReaderPageBar: View {
    let controls: ReaderControls
    let chapter: Int
    let chapters: Int
    let open: (Int) -> Void

    var body: some View {
        HStack {
            Button("Previous chapter", systemImage: "backward.end") { open(chapter - 1) }
                .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).disabled(chapter == 0)
            Spacer()
            controls.turnButton(forward: false)
            Spacer()
            controls.turnButton(forward: true)
            Spacer()
            if chapter + 1 < chapters {
                Button("Next chapter", systemImage: "forward.end") { open(chapter + 1) }
                    .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            } else {
                controls.finishButton
            }
        }.padding(.horizontal, 12).padding(.vertical, 4)
    }
}

/** The lower of the two rows in reach of a thumb. */
struct ReaderBottomBar: View {
    let controls: ReaderControls

    var body: some View {
        HStack(spacing: 0) {
            icon(controls.searchButton)
            Spacer(minLength: 0)
            icon(controls.contentsButton)
            Spacer(minLength: 0)
            controls.turnButton(forward: false)
            Spacer(minLength: 0)
            controls.forwardButton()
            Spacer(minLength: 0)
            icon(controls.appearanceButton)
            Spacer(minLength: 0)
            icon(controls.bookmarkButton)
        }.padding(.horizontal, 12).padding(.vertical, 4).tint(Theme.ivory)
    }

    private func icon(_ button: some View) -> some View {
        button.labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
    }
}

/** All buttons along one side of the page. `hidden` keeps their room, so the text doesn't move. */
struct ReaderRail: View {
    let controls: ReaderControls
    let layout: ReaderLayout
    let hidden: Bool

    var body: some View {
        VStack(spacing: 6) {
            if !hidden {
                ScrollView {
                    VStack(spacing: 2) {
                        icon(controls.searchButton)
                        icon(controls.contentsButton)
                        icon(controls.appearanceButton)
                        icon(controls.bookmarkButton)
                        controls.guideButton
                        controls.speakButton
                        if controls.speaking {
                            controls.speedMenu.foregroundStyle(Theme.muted)
                            controls.sleepMenu.foregroundStyle(Theme.muted)
                        }
                    }.padding(.top, 4).frame(maxWidth: .infinity)
                }
                .scrollIndicators(.hidden)
                controls.turnButton(forward: false, width: 46, height: 60)
                controls.forwardButton(width: 46, height: 60)
            }
        }
        .tint(Theme.ivory)
        .padding(.bottom, 6)
        .frame(width: 55)
        .frame(maxHeight: .infinity)
        .overlay(alignment: layout == .right ? .leading : .trailing) {
            if !hidden { Rectangle().fill(Theme.surfaceVariant).frame(width: 1) }
        }
    }

    private func icon(_ button: some View) -> some View {
        button.labelStyle(.iconOnly).frame(width: 48, height: 44)
    }
}
