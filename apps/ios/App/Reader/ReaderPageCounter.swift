import EnzignCore
import UIKit

/** Keeps the page count of the last chapter, because counting goes through all of its text. */
@MainActor
final class ReaderPageCounter {
    private struct Key: Equatable {
        let chapter: Int
        let font: ReaderFont
        let textSize: Int
        let area: CGSize
    }

    private var kept: (key: Key, pages: ReaderPages)?

    func pages(in document: ReaderDocument, chapter: Int, settings: ReaderSettings, area: CGSize) -> ReaderPages {
        let key = Key(chapter: chapter, font: settings.font, textSize: settings.textSize, area: area)
        if let kept, kept.key == key { return kept.pages }
        let size = CGFloat(settings.textSize)
        var font = UIFont.systemFont(ofSize: size)
        if settings.font == .serif, let serif = font.fontDescriptor.withDesign(.serif) {
            font = UIFont(descriptor: serif, size: size)
        }
        let sample = "It was the first of many quiet evenings, and nobody in the house said a word. "
        let character = (sample as NSString).size(withAttributes: [.font: font]).width / CGFloat(sample.count)
        let line = font.lineHeight, height = max(area.height - line * 1.5, area.height / 2)
        // Lines break before a word that doesn't fit, which leaves about half a word empty.
        let perLine = (min(area.width, 720) - 48) / character - 3
        let pages = ReaderPages(chapter: document.chapters[chapter], textSize: settings.textSize,
                                charactersPerLine: Double(perLine), linesPerPage: Double(height / line),
                                gap: Double(12 / line), blank: Double(size / 2 / line))
        kept = (key, pages)
        return pages
    }
}
