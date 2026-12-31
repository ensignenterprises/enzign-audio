import SwiftUI

enum Bookcase {
    static let post: CGFloat = 15
    static let bay: CGFloat = 218
    static let widest: CGFloat = 1000

    /** The upright boards on both sides, drawn by each shelf so they scroll along. */
    static func posts(_ brush: BookBrush) {
        let light: Stops = [(0, .shade(0.55)), (0.22, .glow(0.2)), (0.45, .shade(0.05)), (0.72, .shade(0.42)),
                            (0.8, .glow(0.13)), (1, .shade(0.6))]
        for left in [0, brush.size.width - post] {
            let board = CGRect(x: left, y: 0, width: post, height: brush.size.height)
            wood(brush, tile: 420, in: board)
            brush.across(light, board, mirrored: left > 0)
        }
    }

    static func wood(_ brush: BookBrush, tile: CGFloat, offset: CGPoint = .zero, in rect: CGRect? = nil) {
        brush.fill(Color(hex: 0x3A2113), rect)
        brush.tile(.wood, width: tile, offset: offset, in: rect)
    }
}

/** The back and sides of the whole case, behind everything that scrolls. */
struct BookcaseBackdrop: View {
    var body: some View {
        Canvas { context, size in
            let brush = BookBrush(context: context, size: size)
            Bookcase.wood(brush, tile: 420)
            brush.fill(.shade(0.72))
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}

/** One opening of the case, lit from the front, with books standing on its floor. */
struct BookcaseBay<Books: View>: View {
    @ViewBuilder let books: () -> Books

    var body: some View {
        books()
            .padding(.horizontal, Bookcase.post)
            .frame(maxWidth: .infinity)
            .frame(height: Bookcase.bay, alignment: .bottom)
            .background {
                Canvas { context, size in
                    let brush = BookBrush(context: context, size: size)
                    Bookcase.wood(brush, tile: 300)
                    brush.down([(0, .shade(0.92)), (0.16, .shade(0.62)), (0.55, .shade(0.42)), (1, .shade(0.72))])
                    let lamp = Color(hex: 0xFFBE6E)
                    brush.around([(0, lamp.opacity(0.2)), (1, lamp.opacity(0))],
                                 center: CGPoint(x: size.width / 2, y: size.height * 0.62),
                                 radius: min(size.width, size.height * 2.4) * 0.7)
                    brush.down([(0, .shade(0.75)), (1, .glow(0.16))], CGRect(x: 0, y: size.height - 13, width: size.width, height: 13))
                    let deep: Stops = [(0, .shade(0.85)), (1, .shade(0))]
                    brush.across(deep, CGRect(x: Bookcase.post, y: 0, width: 22, height: size.height))
                    brush.across(deep, CGRect(x: size.width - Bookcase.post - 22, y: 0, width: 22, height: size.height), mirrored: true)
                    Bookcase.posts(brush)
                }
                .accessibilityHidden(true)
            }
    }
}

/** The front edge of a shelf. Its brass plate names the books above it. */
struct BookcaseBoard: View {
    var title: String?
    var repeated = false

    var body: some View {
        ZStack {
            if let title {
                Text(title)
                    .font(.system(.caption, design: .serif, weight: .semibold))
                    .foregroundStyle(Color(hex: 0x2C1C08))
                    .lineLimit(1)
                    .padding(.horizontal, 17).padding(.vertical, 1)
                    .background { plate }
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityHidden(repeated)
            }
        }
        .padding(.horizontal, 24).padding(.vertical, 4)
        .frame(maxWidth: .infinity, minHeight: 27)
        .background {
            Canvas { context, size in
                let brush = BookBrush(context: context, size: size)
                Bookcase.posts(brush)
                let edge = CGRect(x: Bookcase.post - 2, y: 0, width: size.width - 2 * Bookcase.post + 4, height: size.height)
                Bookcase.wood(brush, tile: 460, offset: CGPoint(x: 130, y: 210), in: edge)
                brush.down([(0, .glow(0.62)), (0.07, .glow(0.2)), (0.45, .glow(0.06)), (0.7, .shade(0.28)),
                            (0.76, .shade(0.6)), (0.8, .glow(0.14)), (1, .shade(0.45))], edge)
            }
            .accessibilityHidden(true)
        }
    }

    private var plate: some View {
        RoundedRectangle(cornerRadius: 2)
            .fill(LinearGradient(stops: [.init(color: Color(hex: 0xF0D796), location: 0), .init(color: Color(hex: 0xC39A4E), location: 0.38),
                                         .init(color: Color(hex: 0xA77C34), location: 0.6), .init(color: Color(hex: 0xD7B469), location: 1)],
                                 startPoint: .top, endPoint: .bottom))
            .shadow(color: .black, radius: 1, y: 1)
            .overlay {
                HStack {
                    screw
                    Spacer()
                    screw
                }.padding(.horizontal, 6)
            }
    }

    private var screw: some View {
        Circle().fill(RadialGradient(colors: [Color(hex: 0xFFF0BD), Color(hex: 0x6D4A14)], center: .topLeading, startRadius: 0, endRadius: 4))
            .frame(width: 4, height: 4)
    }
}
