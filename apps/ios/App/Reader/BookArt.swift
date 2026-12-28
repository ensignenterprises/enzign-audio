import EnzignCore
import SwiftUI

/** The photographs in shared/assets/bookshelf. */
enum ShelfPicture: String, CaseIterable {
    case wood, leather, linen, paper, marbled
    case journalCover = "journal-cover"
    case journalSpine = "journal-spine"
    case mormonCover = "mormon-cover"
    case mormonSpine = "mormon-spine"
    case mormonTitle = "mormon-title"

    private static let loaded: [ShelfPicture: UIImage] = allCases.reduce(into: [:]) { pictures, picture in
        guard let url = Bundle.main.url(forResource: picture.rawValue, withExtension: "webp", subdirectory: "bookshelf"),
              let data = try? Data(contentsOf: url), let image = UIImage(data: data) else { return }
        pictures[picture] = image.preparingForDisplay() ?? image
    }

    /** Null only when the file is missing; books are then drawn in plain colors. */
    var image: UIImage? { Self.loaded[self] }
}

/** What a book is bound in. The volumes of a set match. */
struct BookLook {
    let color: Color
    let label: Color
    let material: ShelfPicture
    let original: ReaderOriginal?

    /** A photographed binding keeps its own color; plain leather and linen are dyed. */
    var dyed: Bool { original == nil }
    var leather: Bool { material != .linen }
    var cover: ShelfPicture? {
        switch original {
        case .journalOfDiscourses: .journalCover
        case .bookOfMormon: .mormonCover
        case nil: nil
        }
    }

    private static let dyes: [UInt32] = [0x7C1F1A, 0x2C5470, 0x4D6B4A, 0x8D6A34, 0x3C5A45, 0x6B3F5C, 0x5B2A1C]

    init(_ name: String) {
        original = ReaderOriginal(name: name)
        switch original {
        case .journalOfDiscourses:
            (color, label, material) = (Color(hex: 0x20222F), Color(hex: 0x5A1512), .journalSpine)
        case .bookOfMormon:
            (color, label, material) = (Color(hex: 0x5A3519), Color(hex: 0x120C0A), .mormonSpine)
        case nil:
            let seed = readerCoverHash(name.lowercased())
            color = Color(hex: Self.dyes[Int((seed >> 8) % UInt32(Self.dyes.count))])
            label = Color(hex: 0x17100D)
            material = seed % 2 == 0 ? .leather : .linen
        }
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(red: Double((hex >> 16) & 255) / 255, green: Double((hex >> 8) & 255) / 255, blue: Double(hex & 255) / 255)
    }

    static let gilt = Color(hex: 0xECCA82)
    static let bookInk = Color(hex: 0x2B1D13)
    static let bookPaper = Color(hex: 0xE6D5B0)

    static func shade(_ alpha: Double) -> Color { .black.opacity(alpha) }
    static func glow(_ alpha: Double) -> Color { Color(hex: 0xFFE8C4).opacity(alpha) }
}

typealias Stops = [(Double, Color)]

/** Drawing with photographs, light and gilding. */
struct BookBrush {
    let context: GraphicsContext
    let size: CGSize

    var area: CGRect { CGRect(origin: .zero, size: size) }

    private func gradient(_ stops: Stops) -> Gradient {
        Gradient(stops: stops.map { Gradient.Stop(color: $0.1, location: $0.0) })
    }

    func fill(_ color: Color, _ rect: CGRect? = nil) {
        context.fill(Path(rect ?? area), with: .color(color))
    }

    func across(_ stops: Stops, _ rect: CGRect? = nil, mirrored: Bool = false) {
        let rect = rect ?? area
        let left = CGPoint(x: rect.minX, y: 0), right = CGPoint(x: rect.maxX, y: 0)
        context.fill(Path(rect), with: .linearGradient(gradient(stops), startPoint: mirrored ? right : left,
                                                       endPoint: mirrored ? left : right))
    }

    func down(_ stops: Stops, _ rect: CGRect? = nil) {
        let rect = rect ?? area
        context.fill(Path(rect), with: .linearGradient(gradient(stops), startPoint: CGPoint(x: 0, y: rect.minY),
                                                       endPoint: CGPoint(x: 0, y: rect.maxY)))
    }

    func around(_ stops: Stops, center: CGPoint, radius: CGFloat) {
        context.fill(Path(area), with: .radialGradient(gradient(stops), center: center, startRadius: 0, endRadius: radius))
    }

    /** Repeats a picture over the area, each copy `width` wide. */
    func tile(_ picture: ShelfPicture, width: CGFloat, offset: CGPoint = .zero, multiply: Bool = false, in rect: CGRect? = nil) {
        guard let image = picture.image else { return }
        var layer = context
        if multiply { layer.blendMode = .multiply }
        layer.fill(Path(rect ?? area), with: .tiledImage(Image(uiImage: image), origin: offset, scale: width / image.size.width))
    }

    func stretch(_ picture: ShelfPicture, in rect: CGRect? = nil, opacity: Double = 1, multiply: Bool = false) {
        guard let image = picture.image else { return }
        var layer = context
        layer.opacity = opacity
        if multiply { layer.blendMode = .multiply }
        layer.draw(Image(uiImage: image), in: rect ?? area)
    }

    func binding(_ look: BookLook, tile width: CGFloat, offset: CGPoint = .zero) {
        fill(look.color)
        tile(look.material, width: width, offset: offset, multiply: look.dyed)
    }

    func gilt(at y: CGFloat) {
        across([(0, Color(hex: 0x6D4D1C)), (0.28, Color(hex: 0xD9B566)), (0.4, Color(hex: 0xFBE7AE)),
                (0.62, Color(hex: 0xC79A48)), (1, Color(hex: 0x6D4D1C))],
               CGRect(x: 0, y: y, width: size.width, height: size.height / 180))
    }

    /** One line of lettering, made smaller and then cut off when it is too long. */
    func letter(_ text: String, at center: CGPoint, size: CGFloat, width: CGFloat, color: Color = .gilt, shadow: Bool = true) {
        func set(_ size: CGFloat) -> GraphicsContext.ResolvedText {
            context.resolve(Text(text).font(.system(size: size, weight: .semibold, design: .serif)).foregroundColor(color))
        }
        let endless = CGSize(width: CGFloat.greatestFiniteMagnitude, height: .greatestFiniteMagnitude)
        var line = set(size)
        var measured = line.measure(in: endless)
        if measured.width > width {
            line = set(size * max(0.75, width / measured.width * 0.97))
            measured = line.measure(in: endless)
        }
        let fitted = min(measured.width, width)
        var layer = context
        if shadow { layer.addFilter(.shadow(color: .shade(0.75), radius: 0.3, x: 0, y: 0.7)) }
        layer.draw(line, in: CGRect(x: center.x - fitted / 2, y: center.y - measured.height / 2,
                                    width: fitted + 0.5, height: measured.height))
    }
}

struct SpineArt: View, Equatable {
    let entry: ReaderSpine

    var body: some View {
        Canvas { context, size in
            SpineDrawing(brush: BookBrush(context: context, size: size), entry: entry, look: BookLook(entry.name)).draw()
        }
    }
}

private struct SpineDrawing {
    let brush: BookBrush
    let entry: ReaderSpine
    let look: BookLook

    private var size: CGSize { brush.size }
    private var unit: CGFloat { size.height / 178 }
    private var middle: CGFloat { size.width / 2 }

    func draw() {
        let seed = readerCoverHash(entry.book.title)
        let slide = CGPoint(x: look.dyed ? -CGFloat(seed % 97) * unit : 0, y: -CGFloat(seed % 389) * unit)
        brush.binding(look, tile: look.dyed ? 150 * unit : size.width, offset: slide)
        brush.across([(0, .shade(0.78)), (0.15, .shade(0.22)), (0.33, .glow(0.26)), (0.5, .glow(0.05)),
                      (0.78, .shade(0.28)), (1, .shade(0.82))])
        if look.leather {
            for at in [0.15, 0.37, 0.59, 0.81] { band(at) }
        } else {
            for at in [0.07, 0.09, 0.11, 0.88, 0.9, 0.92] { brush.gilt(at: size.height * at) }
        }
        if !look.dyed {
            originalLabel()
            if entry.volume != nil { number(top: 0.425, color: Color(hex: 0x17100D)) }
        } else if entry.volume != nil {
            upright(from: 0.2, to: 0.58)
            number(top: 0.655, color: look.label)
        } else {
            upright(from: 0.2, to: 0.79)
        }
        brush.down([(0, .glow(0.32)), (0.012, .shade(0.25)), (0.04, .shade(0)), (0.74, .shade(0)), (1, .shade(0.5))])
    }

    private func band(_ at: Double) {
        let top = size.height * at, height = size.height * 0.032
        brush.down([(0, .shade(0)), (0.5, .shade(0.5)), (1, .shade(0))], CGRect(x: 0, y: top, width: size.width, height: height * 2))
        brush.down([(0, .glow(0.42)), (0.45, .glow(0.06)), (1, .shade(0.55))], CGRect(x: 0, y: top, width: size.width, height: height))
        brush.gilt(at: top - size.height * 0.022)
        brush.gilt(at: top + height + size.height * 0.018)
    }

    private func label(_ color: Color, top: Double) -> CGRect {
        let area = CGRect(x: 0, y: size.height * top, width: size.width, height: size.height * 0.145)
        brush.fill(color, area)
        brush.across([(0, .shade(0.7)), (0.25, .shade(0)), (0.36, .glow(0.16)), (0.6, .shade(0)), (1, .shade(0.7))], area)
        brush.gilt(at: area.minY)
        brush.gilt(at: area.maxY)
        return area
    }

    private func originalLabel() {
        let area = label(look.label, top: 0.205)
        let words = look.original == .journalOfDiscourses ? ["Journal", "of", "Discourses"] : ["Book", "of", "Mormon"]
        for (index, word) in words.enumerated() {
            brush.letter(word, at: CGPoint(x: middle, y: area.midY + CGFloat(index - 1) * 8 * unit), size: min(7.2 * unit, size.width * 0.18), width: size.width)
        }
    }

    private func number(top: Double, color: Color) {
        let area = label(color, top: top)
        if let volume = entry.volume {
            brush.letter("\(volume)", at: CGPoint(x: middle, y: area.midY), size: min(19 * unit, size.width * 0.5), width: size.width)
        }
        if let part = entry.part {
            brush.letter(readerRomanNumeral(part), at: CGPoint(x: middle, y: size.height * (top + 0.265)), size: 11 * unit, width: size.width)
        }
    }

    private func upright(from top: Double, to bottom: Double) {
        var turned = brush.context
        turned.translateBy(x: middle, y: size.height * (top + bottom) / 2)
        turned.rotate(by: .degrees(-90))
        BookBrush(context: turned, size: size).letter(entry.name, at: .zero, size: min(14 * unit, size.width * 0.5),
                                                      width: size.height * (bottom - top))
    }
}

struct FrontCoverArt: View, Equatable {
    let entry: ReaderSpine

    var body: some View {
        GeometryReader { bounds in
            let look = BookLook(entry.name)
            let size = bounds.size
            ZStack {
                Canvas { context, size in
                    let brush = BookBrush(context: context, size: size)
                    if let cover = look.cover, cover.image != nil {
                        brush.stretch(cover)
                    } else {
                        brush.binding(look, tile: size.width * 1.3)
                        tool(context, size)
                    }
                }
                if look.cover?.image == nil {
                    Text(entry.name)
                        .font(.system(size: size.width * 0.115, weight: .semibold, design: .serif))
                        .multilineTextAlignment(.center).lineLimit(4).minimumScaleFactor(0.7)
                        .frame(width: size.width * 0.68)
                        .position(x: size.width * 0.53, y: size.height * 0.3)
                    if let volume = entry.volume {
                        Text(["\(volume)", entry.part.map(readerRomanNumeral)].compactMap { $0 }.joined(separator: " · "))
                            .font(.system(size: size.width * 0.13, weight: .semibold, design: .serif))
                            .position(x: size.width * 0.53, y: size.height * 0.52)
                    }
                }
                Canvas { context, size in light(BookBrush(context: context, size: size)) }
            }
            .foregroundStyle(Color.gilt)
        }
    }

    private func tool(_ context: GraphicsContext, _ size: CGSize) {
        let gold = Color(hex: 0xC79D50)
        let line = size.width / 170
        let frame = CGRect(x: size.width * 0.13, y: size.height * 0.06, width: size.width * 0.8, height: size.height * 0.88)
        context.stroke(Path(frame), with: .color(gold), lineWidth: line)
        context.stroke(Path(frame.insetBy(dx: size.width * 0.018, dy: size.width * 0.018)), with: .color(gold.opacity(0.7)), lineWidth: line)
        var turned = context
        turned.translateBy(x: size.width * 0.53, y: size.height * 0.7)
        turned.rotate(by: .degrees(45))
        for half in [0.13, 0.1] {
            let side = size.width * half
            turned.stroke(Path(CGRect(x: -side, y: -side, width: side * 2, height: side * 2)), with: .color(gold), lineWidth: line)
        }
    }

    /** The groove beside the spine and the light from above. */
    private func light(_ brush: BookBrush) {
        let size = brush.size
        brush.across([(0, .shade(0.5)), (0.03, .glow(0.2)), (0.055, .shade(0.05)), (0.075, .shade(0.42)),
                      (0.095, .glow(0.12)), (0.14, .shade(0))])
        brush.around([(0, .glow(0.26)), (0.55, .shade(0)), (1, .shade(0.32))],
                     center: CGPoint(x: size.width * 0.38, y: size.height * 0.18), radius: size.height * 0.95)
        brush.context.stroke(Path(brush.area), with: .color(.glow(0.28)), lineWidth: size.width / 280)
    }
}

/** What the reader sees of the cover once it has turned over: never its front. */
struct InsideCoverArt: View, Equatable {
    let entry: ReaderSpine

    var body: some View {
        Canvas { context, size in
            let brush = BookBrush(context: context, size: size)
            let look = BookLook(entry.name)
            brush.binding(look, tile: size.width)
            let edge = size.width * 0.035
            let lining = CGRect(x: edge, y: edge * 0.8, width: size.width - edge, height: size.height - edge * 1.6)
            brush.fill(.bookPaper, lining)
            brush.stretch(look.original == .bookOfMormon ? .paper : .marbled, in: lining)
            brush.across([(0, .shade(0.05)), (0.6, .shade(0)), (0.88, .shade(0.18)), (1, .shade(0.75))], lining)
        }
    }
}
