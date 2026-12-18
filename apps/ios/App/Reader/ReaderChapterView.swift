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
    let follow: Bool
    let onUserScroll: () -> Void
    let scrolled: (ReaderPosition) -> Void
    let read: (ReaderPosition) -> Void
    let annotate: (ReaderMark, Bool) -> Void
    @State private var frames: [Int: CGRect] = [:]
    @State private var restore: ReaderScrollRestore
    @State private var pending: ReaderScrollRequest?
    @State private var alignedBlock: Int?
    @State private var lastFollow = Date.distantPast
    @Namespace private var pageSpace

    init(document: ReaderDocument, chapter: Int, settings: ReaderSettings, session: ReaderSession, narrator: ReaderNarrator,
         request: ReaderScrollRequest, follow: Bool, onUserScroll: @escaping () -> Void,
         scrolled: @escaping (ReaderPosition) -> Void, read: @escaping (ReaderPosition) -> Void,
         annotate: @escaping (ReaderMark, Bool) -> Void) {
        self.document = document
        self.chapter = chapter
        self.settings = settings
        self.session = session
        self.narrator = narrator
        self.request = request
        self.follow = follow
        self.onUserScroll = onUserScroll
        self.scrolled = scrolled
        self.read = read
        self.annotate = annotate
        _restore = State(initialValue: ReaderScrollRestore(block: request.position.block))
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
                }
                .coordinateSpace(name: pageSpace)
                .simultaneousGesture(DragGesture(minimumDistance: 5).onChanged { _ in
                    restore.userDidScroll()
                    onUserScroll()
                })
                .onPreferenceChange(ReaderBlockFrames.self) { next in
                    frames = next
                    if let block = alignedBlock, let frame = next[block], frame.intersects(CGRect(origin: .zero, size: geometry.size)) {
                        restore.landed(block: block)
                    }
                    align(proxy, height: geometry.size.height)
                    reportScroll()
                }
                .task(id: request) {
                    await Task.yield()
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

    private func seek(_ target: ReaderScrollRequest, proxy: ScrollViewProxy, height: CGFloat) {
        restore.request(block: target.position.block)
        alignedBlock = nil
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
        alignedBlock = target.position.block
        // An already visible target may keep exactly the same frame.
        if frame.minY >= 0 && frame.minY < height { restore.landed(block: target.position.block) }
    }

    private func reportScroll() {
        guard restore.acceptsScrollPosition, !narrator.isPlaying || narrator.session !== session,
              let first = frames.filter({ $0.value.maxY > 0 }).min(by: { $0.value.minY < $1.value.minY })
        else { return }
        let offset = layout(first.key, width: first.value.width).word(y: -first.value.minY)
        scrolled(document.words.position(chapter: chapter, block: first.key, offset: offset))
    }

    private func font(_ block: Int) -> UIFont {
        let size = CGFloat(settings.size.rawValue + (block < 0 ? 8 : 0))
        let regular = UIFont.systemFont(ofSize: size, weight: block < 0 ? .semibold : .regular)
        if block < 0 || settings.font == .serif, let serif = regular.fontDescriptor.withDesign(.serif) {
            return UIFont(descriptor: serif, size: size)
        }
        return regular
    }

    private func layout(_ block: Int, width: CGFloat) -> ReaderLineLayout {
        ReaderLineLayout(text: document.words.text(chapter: chapter, block: block), width: width, font: font(block))
    }

    private func block(_ index: Int, text: String) -> some View {
        ReaderPassageRow(text: text, font: font(index), chapter: chapter, index: index, settings: settings,
                         session: session, narrator: narrator, read: { word in
            read(document.words.position(chapter: chapter, block: index, offset: word))
        }, annotate: annotate)
        .id(index)
        .background {
            GeometryReader { dimensions in
                Color.clear.preference(key: ReaderBlockFrames.self, value: [index: dimensions.frame(in: .named(pageSpace))])
            }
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
    let session: ReaderSession
    let narrator: ReaderNarrator
    let read: (Int) -> Void
    let annotate: (ReaderMark, Bool) -> Void
    @State private var words: [NSRange] = []

    var body: some View {
        let mark = session.mark(chapter: chapter, block: index)
        if text.trimmingCharacters(in: .whitespaces).isEmpty {
            Color.clear.frame(height: font.pointSize / 2)
        } else {
            ReaderPassage(text: text, words: words, font: font, active: activeWord, dimRead: settings.dimRead,
                          marked: mark != nil, read: read, annotate: {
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
