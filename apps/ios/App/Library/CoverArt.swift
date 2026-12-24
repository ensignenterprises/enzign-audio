import EnzignAPI
import EnzignCore
import SwiftUI
import UIKit

/**
 * The server's artwork for an album, book or track. A tile drawn from the
 * title stands in while it loads and when there is none, like the Android
 * app's.
 */
struct CoverArt: View {
    @Environment(LibrarySession.self) private var session: LibrarySession?
    @Environment(\.displayScale) private var scale
    let title: String
    var book = false
    var item: CoverItem?
    /** The longest edge in points, if it is known. */
    var edge: CGFloat = .infinity
    @State private var loaded: (item: CoverItem, image: UIImage)?

    private var image: UIImage? {
        guard let item else { return nil }
        return session?.artwork.cached(item, size) ?? (loaded?.item == item ? loaded?.image : nil) ?? session?.artwork.anySize(item)
    }

    private var size: CoverSize { CoverSize(pixels: Double(edge * scale)) }

    var body: some View {
        ZStack {
            if let image {
                Color.clear.overlay { Image(uiImage: image).resizable().scaledToFill() }
            } else {
                DrawnCover(title: title, book: book)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: book ? 4 : 10))
        .accessibilityHidden(true)
        .task(id: item) {
            guard let item, let image = await session?.artwork.load(item, size) else { return }
            loaded = (item, image)
        }
        // SwiftUI keeps the state of rows that scrolled away, and only the cache is bounded.
        .onDisappear { loaded = nil }
    }
}

extension LibraryArtwork<UIImage> {
    /** Decodes covers off the main thread, so scrolling stays smooth. */
    convenience init(client: Client) {
        self.init(client: client, limit: 64 << 20) { data in
            guard let image = await UIImage(data: data)?.byPreparingForDisplay() else { return nil }
            let width = Int(image.size.width * image.scale), height = Int(image.size.height * image.scale)
            return .init(image: image, bytes: width * height * 4, edge: max(width, height))
        }
    }
}

/** A picture drawn from the title alone. The same title always gets the same one. */
struct DrawnCover: View {
    let title: String
    var book = false

    private static let skies: [Color] = [
        Color(red: 0.90, green: 0.40, blue: 0.25), Color(red: 0.10, green: 0.27, blue: 0.35),
        Color(red: 0.20, green: 0.27, blue: 0.18), Color(red: 0.39, green: 0.22, blue: 0.29),
        Color(red: 0.16, green: 0.25, blue: 0.36), Color(red: 0.67, green: 0.33, blue: 0.20),
    ]
    private static let sun = Color(red: 1, green: 0.87, blue: 0.62)

    var body: some View {
        let seed = Self.stableHash(title)
        let pattern = Int((seed >> 4) & 7)
        let sky = Self.skies[pattern % Self.skies.count]
        Canvas { context, size in
            var random = SeededRandom(seed: UInt64(bitPattern: Int64(seed)))
            let width = size.width
            let height = size.height
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(sky))
            let center = CGPoint(x: width * (0.38 + random.unit() * 0.28), y: height * (book ? 0.55 : 0.36))
            switch pattern {
            case 3, 7:
                for ring in 0..<5 {
                    let radius = width * (0.12 + Double(ring) * 0.09)
                    let rect = CGRect(x: center.x - radius, y: center.y - radius * 0.45, width: radius * 2, height: radius * 0.9)
                    context.stroke(Path(ellipseIn: rect), with: .color(Self.sun.opacity(0.8)), lineWidth: width * 0.012)
                }
                context.fill(Path(ellipseIn: circle(center, width * 0.08)), with: .color(Self.sun))
            case 4, 5:
                for _ in 0..<7 {
                    let point = CGPoint(x: width * random.unit(), y: height * (0.2 + random.unit() * 0.7))
                    let radius = width * (0.04 + random.unit() * 0.07)
                    for petal in 0..<5 {
                        let angle = Double(petal) / 5 * 2 * .pi
                        let offset = CGPoint(x: point.x + cos(angle) * radius, y: point.y + sin(angle) * radius)
                        context.fill(Path(ellipseIn: circle(offset, radius * 0.7)), with: .color(Self.sun.opacity(0.75)))
                    }
                    context.fill(Path(ellipseIn: circle(point, radius * 0.45)), with: .color(sky))
                }
            case 0, 1:
                context.fill(Path(ellipseIn: circle(center, width * 0.22)), with: .color(Self.sun))
                for layer in 0..<3 {
                    var hill = Path()
                    let base = height * (0.62 + Double(layer) * 0.12)
                    hill.move(to: CGPoint(x: 0, y: height))
                    hill.addLine(to: CGPoint(x: 0, y: base))
                    hill.addQuadCurve(
                        to: CGPoint(x: width, y: base - height * 0.05 * random.unit()),
                        control: CGPoint(x: width * random.unit(), y: base - height * (0.1 + random.unit() * 0.15))
                    )
                    hill.addLine(to: CGPoint(x: width, y: height))
                    context.fill(hill, with: .color(.black.opacity(0.18 + Double(layer) * 0.12)))
                }
            default:
                for ring in 0..<16 {
                    let radius = width * (0.2 + Double(ring) * 0.035)
                    let rect = CGRect(x: center.x - radius, y: center.y - radius * 0.72, width: radius * 2, height: radius * 1.44)
                    context.stroke(Path(ellipseIn: rect), with: .color(Self.sun.opacity(0.72)), lineWidth: width * 0.003)
                }
                context.fill(Path(ellipseIn: circle(center, width * 0.19)), with: .color(Self.sun))
                context.fill(
                    Path(ellipseIn: circle(CGPoint(x: center.x + width * 0.055, y: center.y - width * 0.04), width * 0.17)),
                    with: .color(sky)
                )
            }
        }
    }

    private func circle(_ center: CGPoint, _ radius: CGFloat) -> CGRect {
        CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
    }

    /** Java's String.hashCode, stable across launches unlike Swift's hashValue. */
    static func stableHash(_ text: String) -> Int32 {
        text.utf16.reduce(Int32(0)) { $0 &* 31 &+ Int32($1) }
    }
}

private struct SeededRandom {
    private var state: UInt64

    init(seed: UInt64) { state = seed ^ 0x9E37_79B9_7F4A_7C15 }

    mutating func unit() -> Double {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return Double((value ^ (value >> 31)) >> 11) / Double(1 << 53)
    }
}

/** Books are drawn in a portrait ratio; albums are square. */
let bookRatio: CGFloat = 0.68
