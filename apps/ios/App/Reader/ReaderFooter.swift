import EnzignCore
import Observation
import SwiftUI

/** What the chapter shows. Only the views that need it redraw as the text scrolls. */
@MainActor
@Observable
final class ReaderScreen {
    var span: ReaderSpan?
}

/** Where the reader is, below the page: the book from end to end, then the page, the time left and the percentage. */
struct ReaderFooter: View {
    let document: ReaderDocument
    let session: ReaderSession
    let narrator: ReaderNarrator
    let screen: ReaderScreen
    let chapter: Int
    let pages: ReaderPages
    let atEnd: Bool
    /** Whether the voice is reading what is on screen. */
    let following: Bool
    let finished: Bool
    let scrubber: Bool
    let jump: (ReaderPosition) -> Void
    @State private var dragged: Double?

    private var words: ReaderWordIndex { document.words }
    private var last: Double { Double(max(1, words.total - 1)) }

    private var at: ReaderPosition {
        if following, let spoken = narrator.position { return spoken }
        if let top = screen.span?.top, top.chapter == chapter { return top }
        return words.position(chapter: chapter, block: -1)
    }

    var body: some View {
        let at = self.at
        VStack(spacing: 2) {
            if scrubber { track(at) }
            if let dragged {
                let target = words.position(ofWord: Int(dragged * last))
                HStack {
                    Text(document.chapters[target.chapter].title).lineLimit(1)
                    Spacer()
                    Text("\(target.percent)%")
                }
            } else {
                figures(at)
            }
        }
        .font(.footnote)
        .monospacedDigit()
        .foregroundStyle(Theme.muted)
        .padding(.horizontal, 24)
        .padding(.bottom, scrubber ? 0 : 10)
        .frame(maxWidth: 720)
    }

    private func figures(_ at: ReaderPosition) -> some View {
        let page = atEnd ? pages.count : pages.page(block: at.block, part: words.partOfBlock(at))
        let read = words.wordNumber(at) - words.chapterStart(at.chapter)
        let minutes = readingMinutes(words: words.chapterWords(at.chapter) - read)
        let percent = finished ? 100 : at.percent
        return HStack {
            Text("\(page) / \(pages.count)").accessibilityLabel("Page \(page) of \(pages.count) in this chapter")
                .frame(maxWidth: .infinity, alignment: .leading)
            Label("\(minutes) min", systemImage: "clock").labelStyle(.titleAndIcon)
                .accessibilityLabel("\(minutes) minutes left in this chapter")
            Text("\(percent)%").accessibilityLabel("\(percent) percent of the book")
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
    }

    private func track(_ at: ReaderPosition) -> some View {
        let part = dragged ?? min(1, Double(words.wordNumber(at)) / last)
        return GeometryReader { geometry in
            let width = geometry.size.width, middle = geometry.size.height / 2
            let x = { (word: Int) in width * CGFloat(Double(word) / last) }
            Canvas { context, _ in
                let knob = width * CGFloat(part)
                let bar = { (end: CGFloat) in Path(CGRect(x: 0, y: middle - 1.5, width: end, height: 3)) }
                context.fill(bar(width), with: .color(Theme.muted.opacity(0.4)))
                context.fill(bar(knob), with: .color(Theme.ivory))
                for chapter in document.chapters.indices.dropFirst() {
                    context.fill(Path(CGRect(x: x(words.chapterStart(chapter)), y: middle + 5, width: 1, height: 6)), with: .color(Theme.muted))
                }
                for bookmark in session.bookmarks {
                    // A bookmark from another copy of the book can be past the end of this one.
                    let place = words.position(chapter: bookmark.chapter, block: bookmark.item - 1, offset: bookmark.offset)
                    context.fill(ribbon(CGRect(x: x(words.wordNumber(place)) - 3.5, y: middle - 18, width: 7, height: 11)), with: .color(Theme.ivory))
                }
                context.fill(Path(ellipseIn: CGRect(x: knob - 7, y: middle - 7, width: 14, height: 14)),
                             with: .color(Theme.ivory))
            }
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { dragged = min(max(0, $0.location.x / width), 1) }
                .onEnded { _ in
                    if let dragged { jump(words.position(ofWord: Int(dragged * last))) }
                    dragged = nil
                })
        }
        .frame(height: 44)
        .accessibilityElement()
        .accessibilityLabel("Place in book")
        .accessibilityValue("\(at.percent)%")
        .accessibilityAdjustableAction { direction in
            let step = max(1, words.total / 20)
            jump(words.position(ofWord: words.wordNumber(at) + (direction == .increment ? step : -step)))
        }
    }
}

private func ribbon(_ frame: CGRect) -> Path {
    Path { path in
        path.move(to: CGPoint(x: frame.minX, y: frame.minY))
        path.addLine(to: CGPoint(x: frame.maxX, y: frame.minY))
        path.addLine(to: CGPoint(x: frame.maxX, y: frame.maxY))
        path.addLine(to: CGPoint(x: frame.midX, y: frame.maxY - frame.height * 0.25))
        path.addLine(to: CGPoint(x: frame.minX, y: frame.maxY))
        path.closeSubpath()
    }
}

/** Hangs from the top of a page that has a bookmark. */
struct ReaderPageRibbon: View {
    var body: some View {
        ribbon(CGRect(x: 0, y: 0, width: 14, height: 30)).fill(Theme.ivory)
            .frame(width: 14, height: 30)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}
