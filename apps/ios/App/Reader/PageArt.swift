import EnzignCore
import SwiftUI

/** The title page, or the photograph of the original one. */
struct PageArt: View, Equatable {
    let entry: ReaderSpine
    let author: String?
    let chapters: Int?
    let percent: Int?

    private var photographed: Bool { ReaderOriginal(name: entry.name) == .bookOfMormon && ShelfPicture.mormonTitle.image != nil }

    var body: some View {
        GeometryReader { bounds in
            let unit = bounds.size.width / 166
            ZStack {
                Canvas { context, size in
                    let brush = BookBrush(context: context, size: size)
                    if photographed {
                        brush.stretch(.mormonTitle)
                    } else {
                        brush.fill(.bookPaper)
                        brush.stretch(.paper, opacity: 0.55, multiply: true)
                    }
                    brush.across([(0, .shade(0.55)), (0.07, .shade(0.2)), (0.26, .shade(0)), (0.9, .shade(0)), (1, .shade(0.14))])
                    let leaf = size.width / 100
                    for index in 0..<3 {
                        brush.fill(.shade(0.3), CGRect(x: size.width - leaf * (1 + CGFloat(index) * 1.5), y: 0,
                                                       width: leaf * 0.4, height: size.height))
                    }
                }
                if !photographed { print(unit) }
            }
        }
    }

    private func serif(_ size: CGFloat) -> Font { .system(size: size, weight: .semibold, design: .serif) }

    private func print(_ unit: CGFloat) -> some View {
        VStack(spacing: 8 * unit) {
            Text(entry.name).font(serif(20 * unit)).lineLimit(4).minimumScaleFactor(0.7)
            if let author { Text(author).font(serif(13 * unit)).lineLimit(2) }
            Rectangle().frame(width: 42 * unit, height: unit).opacity(0.7).padding(.vertical, 4 * unit)
            if let volume = entry.volume { Text("Volume \(readerRomanNumeral(volume))").font(serif(16 * unit)) }
            if let part = entry.part { Text("Part \(readerRomanNumeral(part))").font(serif(13 * unit)) }
            Spacer(minLength: 0)
            HStack(spacing: 14 * unit) {
                if let chapters { note("list.bullet", "\(chapters)", unit) }
                if let percent { note("bookmark", "\(percent)%", unit) }
            }
        }
        .multilineTextAlignment(.center)
        .foregroundStyle(Color.bookInk)
        .padding(EdgeInsets(top: 32 * unit, leading: 20 * unit, bottom: 16 * unit, trailing: 14 * unit))
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func note(_ image: String, _ text: String, _ unit: CGFloat) -> some View {
        HStack(spacing: 4 * unit) {
            Image(systemName: image).font(.system(size: 11 * unit))
            Text(text).font(serif(13 * unit)).lineLimit(1)
        }
    }
}

/** The closed pages from above or below. */
struct PageEdgesArt: View, Equatable {
    var body: some View {
        Canvas { context, size in
            let brush = BookBrush(context: context, size: size)
            brush.fill(Color(hex: 0xD9C8A4))
            let gap = size.height / 14
            for index in 0..<14 {
                brush.fill(Color(hex: 0xA8946D), CGRect(x: 0, y: CGFloat(index) * gap, width: size.width, height: gap * 0.4))
            }
        }
    }
}

/** The slip of paper that marks how far a book has been read. */
struct SlipArt: View, Equatable {
    let entry: ReaderSpine

    var body: some View {
        Canvas { context, size in
            let brush = BookBrush(context: context, size: size)
            brush.fill(.bookPaper)
            brush.tile(.paper, width: size.width * 4, multiply: true)
            brush.across([(0, .shade(0.18)), (0.3, .shade(0)), (1, .shade(0.14))])
            func line(_ text: String, _ at: Double) {
                brush.letter(text, at: CGPoint(x: size.width / 2, y: size.height * at), size: size.width * 0.35,
                             width: size.width, color: .bookInk, shadow: false)
            }
            line("\(entry.book.position.percent)%", 0.19)
            if let volume = entry.volume {
                // Volumes in the same binding look alike from the front.
                line(["\(volume)", entry.part.map(readerRomanNumeral)].compactMap { $0 }.joined(separator: " "), 0.44)
            }
        }
    }
}

struct RibbonArt: View, Equatable {
    var body: some View {
        Canvas { context, size in
            var path = Path()
            path.move(to: .zero)
            path.addLine(to: CGPoint(x: size.width, y: 0))
            path.addLine(to: CGPoint(x: size.width, y: size.height))
            path.addLine(to: CGPoint(x: size.width / 2, y: size.height * 0.86))
            path.addLine(to: CGPoint(x: 0, y: size.height))
            path.closeSubpath()
            let red = Gradient(colors: [Color(hex: 0x5E1712), Color(hex: 0xB04034), Color(hex: 0x6D1D17)])
            context.fill(path, with: .linearGradient(red, startPoint: .zero, endPoint: CGPoint(x: size.width, y: 0)))
        }
    }
}
