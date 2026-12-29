import EnzignCore
import SwiftUI
import UIKit

struct ReaderScrollRequest: Equatable {
    let id = UUID()
    let position: ReaderPosition
    var centered = false
}

private struct ReaderBlockFrames: PreferenceKey {
    static let defaultValue: [Int: CGRect] = [:]
    static func reduce(value: inout [Int: CGRect], nextValue: () -> [Int: CGRect]) {
        value.merge(nextValue(), uniquingKeysWith: { _, next in next })
    }
}

/** Lazy pages with two-stage restoration. The block first enters the layout, then its saved word is aligned. */
struct ReaderChapterView: View {
    let document: ReaderDocument
    let chapter: Int
    let settings: ReaderSettings
    let session: ReaderSession
    let narrator: ReaderNarrator
    let request: ReaderScrollRequest
    let turn: ReaderPageTurn?
    let follow: Bool
    /** The place on screen, which isn't the saved one while looking around. */
    let place: () -> ReaderPosition
    let stopped: ReaderPosition?
    let found: ReaderFind?
    @Binding var guideTop: CGFloat
    let onUserScroll: () -> Void
    let scrolled: (ReaderPosition) -> Void
    let edges: (ReaderChapterEdges) -> Void
    let shows: (ReaderSpan) -> Void
    let leave: (Bool) -> Void
    /** At this part of the width of the page. */
    let tap: (CGFloat) -> Void
    let hold: (ReaderPosition) -> Void
    let read: (ReaderPosition) -> Void
    let annotate: (ReaderMark, Bool) -> Void
    @State private var frames: [Int: CGRect] = [:]
    @State private var restore = ReaderScrollRestore()
    @State private var pending: ReaderScrollRequest?
    @State private var seen: ReaderPosition?
    @State private var lastFollow = Date.distantPast
    @State private var lines: [ClosedRange<CGFloat>] = []
    @State private var span: ReaderSpan?
    @State private var layouts = ReaderLayouts()
    @Namespace private var pageSpace

    init(document: ReaderDocument, chapter: Int, settings: ReaderSettings, session: ReaderSession, narrator: ReaderNarrator,
         request: ReaderScrollRequest, turn: ReaderPageTurn?, follow: Bool, place: @escaping () -> ReaderPosition, stopped: ReaderPosition?,
         found: ReaderFind?, guideTop: Binding<CGFloat>, onUserScroll: @escaping () -> Void,
         scrolled: @escaping (ReaderPosition) -> Void,
         edges: @escaping (ReaderChapterEdges) -> Void, shows: @escaping (ReaderSpan) -> Void,
         leave: @escaping (Bool) -> Void, tap: @escaping (CGFloat) -> Void,
         hold: @escaping (ReaderPosition) -> Void, read: @escaping (ReaderPosition) -> Void,
         annotate: @escaping (ReaderMark, Bool) -> Void) {
        self.document = document
        self.chapter = chapter
        self.settings = settings
        self.session = session
        self.narrator = narrator
        self.request = request
        self.turn = turn
        self.follow = follow
        self.place = place
        self.stopped = stopped
        self.found = found
        _guideTop = guideTop
        self.onUserScroll = onUserScroll
        self.scrolled = scrolled
        self.edges = edges
        self.shows = shows
        self.leave = leave
        self.tap = tap
        self.hold = hold
        self.read = read
        self.annotate = annotate
    }

    var body: some View {
        GeometryReader { geometry in
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        block(-1, text: document.chapters[chapter].title)
                        ForEach(document.chapters[chapter].blocks.indices, id: \.self) { index in
                            block(index, text: document.chapters[chapter].blocks[index])
                        }
                    }
                    .padding(.horizontal, 24)
                    .padding(.top, 22)
                    .padding(.bottom, geometry.size.height / 2)
                    // The margins and the gaps between paragraphs. The paragraphs in front take their own taps.
                    .background {
                        Color.clear.contentShape(Rectangle()).onTapGesture { tap($0.x / geometry.size.width) }
                            .accessibilityHidden(true)
                    }
                }
                .coordinateSpace(name: pageSpace)
                .simultaneousGesture(DragGesture(minimumDistance: 5).onChanged { _ in
                    userDidScroll()
                })
                .onPreferenceChange(ReaderBlockFrames.self) { next in
                    frames = next
                    align(proxy, height: geometry.size.height)
                    reportScroll()
                    measure(height: geometry.size.height)
                    reportEdges(height: geometry.size.height)
                }
                .onChange(of: turn) {
                    if let turn { advance(turn, proxy: proxy, height: geometry.size.height) }
                }
                .onChange(of: guided) {
                    measure(height: geometry.size.height)
                    reportEdges(height: geometry.size.height)
                }
                .onChange(of: lines) { reportEdges(height: geometry.size.height) }
                .onChange(of: guideTop) { reportEdges(height: geometry.size.height) }
                .overlay { if guided { ReaderGuideShade(band: ReaderGuide.band(lines, top: guideTop)) } }
                .onChange(of: settings.textSize) { keepPlace() }
                .onChange(of: settings.layout) { keepPlace() }
                .task(id: request) {
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    seek(request, proxy: proxy, height: geometry.size.height)
                }
                .background {
                    ReaderFollowObserver(narrator: narrator) { at in
                        guard follow, narrator.isPlaying, narrator.session === session, let at, at.chapter == chapter,
                              Date().timeIntervalSince(lastFollow) >= 0.14 else { return }
                        if let frame = frames[at.block] {
                            let y = frame.minY + layout(at.block, width: frame.width).y(word: at.offset)
                            if abs(y - geometry.size.height / 2) <= geometry.size.height / 5 { return }
                        }
                        lastFollow = Date()
                        seek(ReaderScrollRequest(position: at, centered: true), proxy: proxy, height: geometry.size.height)
                    }
                }
            }
        }
        .frame(maxWidth: 720)
    }

    private var speaking: Bool { narrator.isPlaying && narrator.session === session }

    private var lastBlock: Int { document.chapters[chapter].blocks.count - 1 }

    private func userDidScroll() {
        restore.userDidScroll(canceling: request.id)
        pending = nil
        onUserScroll()
    }

    /** The spoken word shows the line by itself. */
    private var guided: Bool { settings.lineGuide && !(speaking && follow) }

    private func advance(_ turn: ReaderPageTurn, proxy: ScrollViewProxy, height: CGFloat) {
        if guided, let next = ReaderGuide.next(lines, top: guideTop, forward: turn.forward) {
            guideTop = next
        } else {
            guideTop = turn.forward ? 0 : .greatestFiniteMagnitude
            turnPage(turn, proxy: proxy, height: height)
        }
    }

    /** The page buttons go on past an edge while the line guide has more lines on the page. */
    private func reportEdges(height: CGFloat) {
        var next = ReaderChapterEdges(frames: frames, height: height, lastBlock: lastBlock)
        if guided {
            if ReaderGuide.next(lines, top: guideTop, forward: false) != nil { next.start = false }
            if ReaderGuide.next(lines, top: guideTop, forward: true) != nil { next.end = false }
        }
        edges(next)
    }

    /** Which words, and for the guide which whole lines, are on screen. */
    private func measure(height: CGFloat) {
        layouts.keep(Set(frames.keys))
        let end = height - font(0).lineHeight
        let shown = frames.filter { $0.value.maxY > 0 && $0.value.minY < height }
        guard let first = shown.min(by: { $0.value.minY < $1.value.minY }) else { return }
        let last = shown.filter { $0.value.minY < end }.max { $0.value.minY < $1.value.minY } ?? first
        let next = ReaderSpan(
            top: document.words.position(chapter: chapter, block: first.key,
                                         offset: layout(first.key, width: first.value.width).word(y: -first.value.minY)),
            bottom: document.words.position(chapter: chapter, block: last.key,
                                            offset: layout(last.key, width: last.value.width).lastWord(y: end - last.value.minY)))
        if span != next {
            span = next
            shows(next)
        }
        guard guided else { return }
        let whole = shown.sorted { $0.key < $1.key }.flatMap { block, frame -> [ClosedRange<CGFloat>] in
            guard !document.words.text(chapter: chapter, block: block).allSatisfy(\.isWhitespace) else { return [] }
            return layout(block, width: frame.width).lines.map { frame.minY + $0.lowerBound...frame.minY + $0.upperBound }
        }.filter { $0.lowerBound >= 0 && $0.upperBound <= height }
        if lines != whole { lines = whole }
    }

    private func turnPage(_ turn: ReaderPageTurn, proxy: ScrollViewProxy, height: CGFloat) {
        switch readerPageMove(forward: turn.forward, frames: frames, height: height,
                              overlap: font(0).lineHeight * 1.5, lastBlock: lastBlock) {
        case .leaveChapter: leave(turn.forward)
        case let .scroll(block, top):
            guard let frame = frames[block] else { return }
            userDidScroll()
            proxy.scrollTo(block, anchor: UnitPoint(x: 0.5, y: top / (height - frame.height)))
        case let .align(block, toTop):
            userDidScroll()
            proxy.scrollTo(block, anchor: toTop ? .top : .bottom)
        case nil: break
        }
    }

    /** Larger text moves every line. The next layout puts the same word back at the top. */
    private func keepPlace() {
        if speaking && follow { return }
        // While the voice reads elsewhere, the saved place is the voice's and `seen` is the reader's.
        let place = speaking ? seen ?? request.position : place()
        guard place.chapter == chapter else { return }
        let target = ReaderScrollRequest(position: place)
        if restore.begin(target.id) { pending = target }
    }

    private func seek(_ target: ReaderScrollRequest, proxy: ScrollViewProxy, height: CGFloat) {
        guard restore.begin(target.id) else { return }
        pending = target
        if frames[target.position.block] == nil {
            proxy.scrollTo(target.position.block, anchor: .top)
        } else {
            align(proxy, height: height)
        }
    }

    private func align(_ proxy: ScrollViewProxy, height: CGFloat) {
        guard let target = pending, let frame = frames[target.position.block], frame.width > 0, height > 0 else { return }
        pending = nil
        let point = layout(target.position.block, width: frame.width).y(word: target.position.offset)
        let destination: CGFloat = target.centered ? height / 2 : 0
        let difference = frame.height - height
        let anchor = abs(difference) < 1 ? .top : UnitPoint(x: 0.5, y: (point - destination) / difference)
        proxy.scrollTo(target.position.block, anchor: anchor)
    }

    private func reportScroll() {
        guard restore.acceptsScrollPosition(for: request.id),
              let first = frames.filter({ $0.value.maxY > 0 }).min(by: { $0.value.minY < $1.value.minY })
        else { return }
        let offset = layout(first.key, width: first.value.width).word(y: -first.value.minY)
        let top = document.words.position(chapter: chapter, block: first.key, offset: offset)
        seen = top
        if !speaking { scrolled(top) }
    }

    private func font(_ block: Int) -> UIFont {
        let size = CGFloat(settings.textSize + (block < 0 ? 8 : 0))
        let regular = UIFont.systemFont(ofSize: size, weight: block < 0 ? .semibold : .regular)
        if block < 0 || settings.font == .serif, let serif = regular.fontDescriptor.withDesign(.serif) {
            return UIFont(descriptor: serif, size: size)
        }
        return regular
    }

    private func layout(_ block: Int, width: CGFloat) -> ReaderLineLayout {
        layouts.layout(block, width: width, font: font(block)) { document.words.text(chapter: chapter, block: block) }
    }

    private func block(_ index: Int, text: String) -> some View {
        ReaderPassageRow(text: text, font: font(index), chapter: chapter, index: index, settings: settings,
                         found: found.flatMap { document.words.words($0.words, chapter: chapter, block: index) },
                         session: session, narrator: narrator, tap: { x in
            // The row starts at the margin of the page.
            let width = (frames[index]?.width ?? 0) + 48
            tap((x + 24) / width)
        }, hold: { word in
            hold(document.words.position(chapter: chapter, block: index, offset: word))
        }, read: { word in
            read(document.words.position(chapter: chapter, block: index, offset: word))
        }, annotate: annotate)
        .overlay(alignment: .leading) {
            if stopped?.block == index {
                Rectangle().fill(Theme.ivory).frame(width: 2).offset(x: -12)
                    .accessibilityElement().accessibilityLabel("You stopped here")
            }
        }
        .id(index)
        .background {
            GeometryReader { dimensions in
                Color.clear.preference(key: ReaderBlockFrames.self, value: [index: dimensions.frame(in: .named(pageSpace))])
            }
        }
    }
}

/** Line layouts of the paragraphs near the screen, so scrolling doesn't set the same text again. */
@MainActor
private final class ReaderLayouts {
    private struct Kept {
        let width: CGFloat
        let font: UIFont
        let layout: ReaderLineLayout
    }

    private var kept: [Int: Kept] = [:]

    func layout(_ block: Int, width: CGFloat, font: UIFont, text: () -> String) -> ReaderLineLayout {
        if let known = kept[block], known.width == width, known.font == font { return known.layout }
        let layout = ReaderLineLayout(text: text(), width: width, font: font)
        kept[block] = Kept(width: width, font: font, layout: layout)
        return layout
    }

    func keep(_ blocks: Set<Int>) {
        if kept.count > blocks.count + 20 { kept = kept.filter { blocks.contains($0.key) } }
    }
}

/** Dims everything outside `band`. */
private struct ReaderGuideShade: View {
    let band: ClosedRange<CGFloat>?

    var body: some View {
        if let band {
            VStack(spacing: 0) {
                Theme.background.opacity(0.78).frame(height: max(0, band.lowerBound))
                Color.clear.frame(height: band.upperBound - band.lowerBound)
                Theme.background.opacity(0.78)
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
    }
}

private struct ReaderFollowObserver: View {
    let narrator: ReaderNarrator
    let update: (ReaderPosition?) -> Void

    var body: some View {
        Color.clear.onChange(of: narrator.position) { update(narrator.position) }
    }
}

private struct ReaderPassageRow: View {
    let text: String
    let font: UIFont
    let chapter: Int
    let index: Int
    let settings: ReaderSettings
    let found: Range<Int>?
    let session: ReaderSession
    let narrator: ReaderNarrator
    let tap: (CGFloat) -> Void
    let hold: (Int) -> Void
    let read: (Int) -> Void
    let annotate: (ReaderMark, Bool) -> Void
    @State private var words: [NSRange] = []

    var body: some View {
        let mark = session.mark(chapter: chapter, block: index)
        if text.trimmingCharacters(in: .whitespaces).isEmpty {
            Color.clear.frame(height: font.pointSize / 2)
        } else {
            ReaderPassage(text: text, words: words, font: font, active: activeWord, dimRead: settings.dimRead,
                          marked: mark != nil, found: found, tap: tap, hold: hold, read: read, annotate: {
                annotate(mark ?? ReaderMark(chapter: chapter, item: index + 1, note: ""), mark != nil)
            })
            .frame(maxWidth: .infinity, alignment: .leading)
            .onAppear { words = readerWords(text) }
        }
    }

    private var activeWord: Int? {
        guard narrator.session === session, let at = narrator.position else { return nil }
        if at.chapter > chapter || (at.chapter == chapter && at.block > index) { return words.count }
        return at.chapter == chapter && at.block == index ? at.offset : nil
    }
}
