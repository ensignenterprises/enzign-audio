import EnzignCore
import SwiftUI

/** What the buttons around the page show and do. Each `ReaderLayout` puts them somewhere else. */
@MainActor
struct ReaderControls {
    let narrator: ReaderNarrator
    let speaking: Bool
    let guide: Bool
    let bookmarked: Bool
    let canBookmark: Bool
    let canTurnBack: Bool
    let canTurnOn: Bool
    let canFinish: Bool
    let search: () -> Void
    let contents: () -> Void
    let appearance: () -> Void
    let bookmark: () -> Void
    let speak: () -> Void
    let toggleGuide: () -> Void
    let turn: (Bool) -> Void
    let finish: () -> Void

    var searchButton: some View {
        Button("Search this book", systemImage: "magnifyingglass", action: search).keyboardShortcut("f")
    }

    var contentsButton: some View {
        Button("Bookmarks and chapters", systemImage: "list.bullet", action: contents)
    }

    var appearanceButton: some View {
        Button("Text and voice", systemImage: "textformat.size", action: appearance)
    }

    var bookmarkButton: some View {
        Button("Bookmark", systemImage: bookmarked ? "bookmark.fill" : "bookmark", action: bookmark)
            .accessibilityAddTraits(bookmarked ? .isSelected : [])
            .disabled(!canBookmark)
    }

    var speakButton: some View {
        Button(speaking ? "Pause" : "Read aloud", systemImage: speaking ? "pause.fill" : "speaker.wave.2", action: speak)
            .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            .foregroundStyle(speaking ? Theme.gold : Theme.muted)
            .disabled(narrator.voices.isEmpty)
    }

    var guideButton: some View {
        Button("Line guide", systemImage: "rectangle.center.inset.filled", action: toggleGuide)
            .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            .foregroundStyle(guide ? Theme.ivory : Theme.muted)
            .background(guide ? Theme.surfaceVariant : .clear, in: RoundedRectangle(cornerRadius: 8))
            .accessibilityAddTraits(guide ? .isSelected : [])
    }

    var speedMenu: some View {
        Menu("\(narrator.speed.formatted())×") {
            ForEach([Float(1), 1.25, 1.5, 2], id: \.self) { value in
                Button("\(value.formatted())×") { narrator.rate(value) }
            }
            Button("Custom speed…", action: appearance)
        }
        .frame(minWidth: 44, minHeight: 44)
    }

    var sleepMenu: some View {
        Menu {
            ForEach(ReaderSleep.allCases, id: \.self) { value in
                Button {
                    narrator.setSleep(value)
                } label: {
                    if narrator.sleep == value { Label(value.rawValue, systemImage: "checkmark") }
                    else { Text(value.rawValue) }
                }
            }
        } label: { Image(systemName: "moon.zzz").accessibilityLabel("Sleep timer") }
            .frame(minWidth: 44, minHeight: 44)
    }

    func turnButton(forward: Bool, width: CGFloat = 64, height: CGFloat = 48) -> some View {
        Button { turn(forward) } label: {
            Image(systemName: forward ? "chevron.down" : "chevron.up").font(.title3)
                .frame(width: width, height: height)
                .contentShape(Rectangle())
                .overlay { RoundedRectangle(cornerRadius: 8).stroke(Theme.muted.opacity(0.6)) }
        }
        .accessibilityLabel(forward ? "Page down" : "Page up")
        .disabled(forward ? !canTurnOn : !canTurnBack)
    }

    var finishButton: some View {
        Button("Mark finished", systemImage: "checkmark.circle", action: finish)
            .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).disabled(!canFinish)
    }

    /** At the end of the book there is no page left to turn to, so the button finishes it. */
    @ViewBuilder
    func forwardButton(width: CGFloat = 64, height: CGFloat = 48) -> some View {
        if canTurnOn {
            turnButton(forward: true, width: width, height: height)
        } else {
            finishButton.frame(width: width, height: height)
        }
    }
}
