import EnzignCore
import SwiftUI
import UIKit

struct ReaderPassage: UIViewRepresentable {
    let text: String
    let words: [NSRange]
    let font: UIFont
    let active: Int?
    let dimRead: Bool
    let marked: Bool
    /** The words of a search result, marked until the next jump. */
    var found: Range<Int>?
    /** Where in the row, from its left edge. */
    let tap: (CGFloat) -> Void
    let hold: (Int) -> Void
    let read: (Int) -> Void
    let annotate: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView(usingTextLayoutManager: false)
        view.isScrollEnabled = false
        view.isEditable = false
        view.isSelectable = false
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        let tap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tap(_:)))
        let longPress = UILongPressGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.longPress(_:)))
        tap.require(toFail: longPress)
        view.addGestureRecognizer(tap)
        view.addGestureRecognizer(longPress)
        view.accessibilityCustomActions = [
            UIAccessibilityCustomAction(name: "Read from here") { [weak coordinator = context.coordinator] _ in
                coordinator?.passage.read(0)
                return true
            },
            UIAccessibilityCustomAction(name: "Highlight paragraph") { [weak coordinator = context.coordinator] _ in
                coordinator?.passage.annotate()
                return true
            },
        ]
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        update(view, coordinator: context.coordinator)
    }

    func update(_ view: UITextView, coordinator: Coordinator) {
        // The row computes word ranges on appear, after the first text layout.
        let wordsChanged = coordinator.passage.words != words
        coordinator.passage = self
        view.backgroundColor = marked ? UIColor.systemOrange.withAlphaComponent(0.18) : .clear
        // Replace attributes in place for playback updates, keeping the TextKit layout intact.
        if view.text == text, view.textStorage.length > 0, coordinator.font == font {
            guard wordsChanged || coordinator.active != active || coordinator.dimRead != dimRead
                || coordinator.found != found else { return }
            view.textStorage.beginEditing()
            style(view.textStorage)
            view.textStorage.endEditing()
        } else {
            let content = NSMutableAttributedString(string: text, attributes: [.font: font])
            style(content)
            view.attributedText = content
            coordinator.font = font
        }
        coordinator.active = active
        coordinator.dimRead = dimRead
        coordinator.found = found
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width > 0 else { return nil }
        return uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
    }

    private func style(_ content: NSMutableAttributedString) {
        let range = NSRange(location: 0, length: content.length)
        content.removeAttribute(.backgroundColor, range: range)
        content.addAttribute(.foregroundColor, value: UIColor(Theme.ivory), range: range)
        if let active, dimRead, active > 0 {
            let end = words.indices.contains(active) ? words[active].location : content.length
            content.addAttribute(.foregroundColor, value: UIColor(Theme.muted), range: NSRange(location: 0, length: end))
        }
        // The row computes word ranges on appear, so they can still be missing here.
        if let found, !found.isEmpty, words.indices.contains(found.upperBound - 1) {
            content.addAttributes([.backgroundColor: UIColor(Theme.ivory), .foregroundColor: UIColor(Theme.background)],
                                  range: NSUnionRange(words[found.lowerBound], words[found.upperBound - 1]))
        }
        if let active, words.indices.contains(active) {
            content.addAttributes([.backgroundColor: UIColor(Theme.gold), .foregroundColor: UIColor.black], range: words[active])
        }
    }

    @MainActor
    final class Coordinator: NSObject {
        var passage: ReaderPassage
        var font: UIFont?
        var active: Int?
        var dimRead = true
        var found: Range<Int>?

        init(_ passage: ReaderPassage) { self.passage = passage }

        @objc func tap(_ gesture: UITapGestureRecognizer) { passage.tap(gesture.location(in: gesture.view).x) }

        @objc func longPress(_ gesture: UILongPressGestureRecognizer) {
            guard gesture.state == .began, let view = gesture.view as? UITextView else { return }
            let character = view.layoutManager.characterIndex(for: gesture.location(in: view),
                                                               in: view.textContainer, fractionOfDistanceBetweenInsertionPoints: nil)
            passage.hold(readerWord(at: character, in: passage.words))
        }
    }
}

@MainActor
struct ReaderLineLayout {
    private let container: NSTextContainer
    private let manager = NSLayoutManager()
    private let storage: NSTextStorage
    private let words: [NSRange]

    init(text: String, width: CGFloat, font: UIFont) {
        words = readerWords(text)
        container = NSTextContainer(size: CGSize(width: width, height: .greatestFiniteMagnitude))
        container.lineFragmentPadding = 0
        storage = NSTextStorage(string: text, attributes: [.font: font])
        storage.addLayoutManager(manager)
        manager.addTextContainer(container)
        manager.ensureLayout(for: container)
    }

    func y(word: Int) -> CGFloat {
        guard words.indices.contains(word) else { return 0 }
        let glyph = manager.glyphIndexForCharacter(at: words[word].location)
        return manager.lineFragmentRect(forGlyphAt: glyph, effectiveRange: nil).minY
    }

    /** Top and bottom of each line. */
    var lines: [ClosedRange<CGFloat>] {
        var lines: [ClosedRange<CGFloat>] = []
        manager.enumerateLineFragments(forGlyphRange: manager.glyphRange(for: container)) { rect, _, _, _, _ in
            lines.append(rect.minY...rect.maxY)
        }
        return lines
    }

    func lastWord(y: CGFloat) -> Int {
        guard manager.numberOfGlyphs > 0 else { return 0 }
        let glyph = manager.glyphIndex(for: CGPoint(x: 0, y: max(0, y)), in: container)
        var line = NSRange()
        manager.lineFragmentRect(forGlyphAt: glyph, effectiveRange: &line)
        return readerWord(at: manager.characterIndexForGlyph(at: max(line.location, NSMaxRange(line) - 1)), in: words)
    }

    func word(y: CGFloat) -> Int {
        let character = manager.characterIndex(for: CGPoint(x: 0, y: max(0, y)), in: container,
                                               fractionOfDistanceBetweenInsertionPoints: nil)
        return readerWord(at: character, in: words)
    }
}
