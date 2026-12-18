import EnzignCore
import SwiftUI

struct ReaderBookshelves: View {
    let books: [ReaderBook]
    let listen: (ReaderBook) -> Void
    let open: (ReaderBook) -> Void

    private var started: [ReaderBook] {
        ReaderListening.recent(books)
    }

    var body: some View {
        if let latest = started.first {
            Button { listen(latest) } label: {
                HStack(spacing: 14) {
                    Image(systemName: "play.circle.fill").font(.largeTitle)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Continue listening").font(.headline)
                        Text(latest.title).font(.subheadline).lineLimit(1)
                    }
                    Spacer()
                    Text("\(latest.position.percent)%").monospacedDigit()
                }
                .padding(16)
                .background(Theme.gold.opacity(0.12), in: RoundedRectangle(cornerRadius: 14))
            }
            .padding(.horizontal, 20)
            VStack(alignment: .leading, spacing: 8) {
                heading("Continue reading")
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .top, spacing: 16) {
                        ForEach(started) { book in
                            Button { open(book) } label: {
                                VStack(alignment: .leading, spacing: 8) {
                                    ReaderBookCover(book: book)
                                        .aspectRatio(0.71, contentMode: .fit)
                                        .rotationEffect(.degrees(readerCoverHash(book.title) % 2 == 0 ? -2 : 2))
                                    Text(book.title).font(Theme.serif(16)).lineLimit(2)
                                    HStack {
                                        ProgressView(value: Double(book.position.percent), total: 100)
                                        Text("\(book.position.percent)%").font(.caption)
                                    }.foregroundStyle(Theme.muted)
                                }.frame(width: 124)
                            }.buttonStyle(.plain)
                        }
                    }.padding(.horizontal, 24).padding(.vertical, 4)
                }
                .scrollIndicators(.hidden)
                WoodenPlank().padding(.horizontal, 16)
            }
        }
        ForEach(readerShelves(books)) { shelf in
            VStack(alignment: .leading, spacing: 8) {
                heading(shelf.title)
                ViewThatFits(in: .horizontal) {
                    WrappedSpines(available: 680, shelf: shelf, open: open)
                    WrappedSpines(available: 440, shelf: shelf, open: open)
                    WrappedSpines(available: 310, shelf: shelf, open: open)
                    WrappedSpines(available: 235, shelf: shelf, open: open)
                }.padding(.horizontal, 16)
            }
        }
    }

    private func heading(_ label: String) -> some View {
        Text(label).font(Theme.serif(24)).padding(.horizontal, 24).accessibilityAddTraits(.isHeader)
    }
}

private struct WrappedSpines: View {
    let available: CGFloat
    let shelf: ReaderShelfGroup
    let listen: (ReaderBook) -> Void
    let open: (ReaderBook) -> Void

    private var rows: [[ReaderSpine]] {
        var list: [[ReaderSpine]] = [[]]
        var used: CGFloat = 0
        for spine in shelf.books {
            let width = CGFloat(readerSpineWidth(spine.book) + 3)
            if used > 0 && used + width > available - 16 {
                list.append([])
                used = 0
            }
            list[list.count - 1].append(spine)
            used += width
        }
        return list
    }

    var body: some View {
        let rows = rows
        VStack(spacing: 8) {
            ForEach(rows.indices, id: \.self) { index in
                VStack(spacing: 0) {
                    HStack(alignment: .bottom, spacing: 3) {
                        ForEach(rows[index], id: \.book.id) { entry in
                            Button { open(entry.book) } label: {
                                let width = CGFloat(readerSpineWidth(entry.book))
                                let height = CGFloat(readerSpineHeight(entry.book))
                                let binding = ReaderBinding(title: entry.volume == nil ? entry.book.title : shelf.id)
                                BindingArt(binding: binding, seed: readerCoverHash(entry.book.title), spine: true)
                                    .overlay {
                                        Text(entry.volume.map { "Volume \($0)" } ?? entry.book.title)
                                            .font(Theme.serif(14))
                                            .lineLimit(1)
                                            .frame(width: height - 52)
                                            .rotationEffect(.degrees(-90))
                                            .foregroundStyle(binding.foil)
                                    }
                                    .overlay(alignment: .topTrailing) {
                                        if entry.book.lastOpened != .distantPast {
                                            ReaderRibbon().padding(.trailing, 3)
                                        }
                                    }
                                    .frame(width: width, height: height)
                                    .clipShape(.rect(topLeadingRadius: 4, topTrailingRadius: 4))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(entry.book.title)
                        }
                        Spacer(minLength: 0)
                    }.padding(.horizontal, 8)
                    WoodenPlank()
                }
            }
        }.frame(minWidth: available)
    }
}

private struct ReaderBinding {
    let colors: [Color]
    let style: ReaderCoverStyle

    var cloth: Color { colors[0] }
    var shadow: Color { colors[1] }
    var trim: Color { colors[2] }
    var foil: Color { colors[3] }

    init(title: String) {
        let palette: [[UInt32]] = [
            [0x274759, 0x132630, 0x597B80, 0xD9BE8D],
            [0x693A32, 0x361E1C, 0xAA6954, 0xF2D5A3],
            [0x3E503C, 0x212D21, 0x778365, 0xE0CA95],
            [0x5B435A, 0x2F2336, 0x897282, 0xE8CAA0],
            [0x755035, 0x3D2D1D, 0xAA804D, 0xF1D6A3],
        ]
        let seed = readerCoverHash(title)
        let base = palette[Int((seed >> 8) % UInt32(palette.count))]
        style = readerCoverStyle(title)
        colors = (style == .paper ? [base[3], 0xA28569, 0xF0E3CC, 0x37291F] : base).map { value in
            Color(red: Double((value >> 16) & 255) / 255, green: Double((value >> 8) & 255) / 255, blue: Double(value & 255) / 255)
        }
    }
}

struct ReaderBookCover: View {
    let book: ReaderBook

    var body: some View {
        let binding = ReaderBinding(title: book.title)
        BindingArt(binding: binding, seed: readerCoverHash(book.title), spine: false)
            .overlay(alignment: .top) {
                Text(book.title).font(Theme.serif(17)).foregroundStyle(binding.foil)
                    .multilineTextAlignment(.center).lineLimit(4)
                    .padding(.top, 20).padding(.horizontal, 13)
            }
            .overlay(alignment: .topTrailing) {
                if book.lastOpened != .distantPast { ReaderRibbon().padding(.trailing, 8) }
            }
            .clipShape(.rect(topLeadingRadius: 3, bottomLeadingRadius: 3, bottomTrailingRadius: 8, topTrailingRadius: 8))
            .accessibilityHidden(true)
    }
}

private struct BindingArt: View {
    let binding: ReaderBinding
    let seed: UInt32
    let spine: Bool

    var body: some View {
        LinearGradient(colors: [binding.shadow, binding.cloth, binding.cloth, binding.shadow],
                       startPoint: .leading, endPoint: .trailing)
            .overlay {
                Canvas { context, size in
                    if spine {
                        let doubleBand = binding.style == .bands || binding.style == .leather
                        let bands = doubleBand ? [11, 24, size.height - 24, size.height - 11] : [11, size.height - 11]
                        for y in bands {
                            context.fill(Path(CGRect(x: 4, y: y, width: size.width - 8, height: 1)),
                                         with: .color(binding.foil.opacity(0.55)))
                        }
                    } else {
                        let inset = size.width * 0.09
                        switch binding.style {
                        case .cloth, .leather:
                            let margins = binding.style == .leather ? [inset, inset + 4] : [inset]
                            for margin in margins {
                                let rect = CGRect(origin: .zero, size: size).insetBy(dx: margin, dy: margin)
                                context.stroke(Path(rect), with: .color(binding.foil.opacity(0.65)))
                            }
                            for index in 0..<(binding.style == .leather ? 55 : 95) {
                                let x = size.width * CGFloat((seed &+ UInt32(index) * 83) % 257) / 257
                                let y = size.height * CGFloat((seed &+ UInt32(index) * 37) % 263) / 263
                                context.fill(Path(CGRect(x: x, y: y, width: 3, height: 1)), with: .color(.black.opacity(0.15)))
                            }
                        case .paper:
                            context.fill(Path(CGRect(x: inset, y: size.height * 0.13, width: size.width - 2 * inset,
                                                     height: size.height * 0.47)), with: .color(binding.trim))
                        case .bands:
                            for band in 0..<3 {
                                context.fill(Path(CGRect(x: 0, y: size.height * (0.54 + CGFloat(band) * 0.1), width: size.width,
                                                         height: size.height * 0.035)), with: .color(binding.trim))
                            }
                        }
                    }
                }
            }
    }
}

private struct WoodenPlank: View {
    var body: some View {
        LinearGradient(stops: [
            .init(color: Color(red: 0.67, green: 0.46, blue: 0.30), location: 0),
            .init(color: Color(red: 0.52, green: 0.33, blue: 0.21), location: 0.17),
            .init(color: Color(red: 0.34, green: 0.20, blue: 0.12), location: 0.80),
            .init(color: Color(red: 0.15, green: 0.09, blue: 0.06), location: 1),
        ], startPoint: .top, endPoint: .bottom)
        .frame(height: 13)
        .overlay {
            Canvas { context, size in
                for line in 0..<4 {
                    let y = size.height * (0.18 + CGFloat(line) * 0.15)
                    var path = Path()
                    path.move(to: CGPoint(x: 0, y: y))
                    path.addCurve(to: CGPoint(x: size.width, y: y - 1),
                                  control1: CGPoint(x: size.width * 0.28, y: y - 2),
                                  control2: CGPoint(x: size.width * 0.7, y: y + 3))
                    context.stroke(path, with: .color(.black.opacity(0.17)))
                }
            }
        }
        .accessibilityHidden(true)
    }
}

struct ReaderRibbon: View {
    var body: some View {
        Canvas { context, size in
            var path = Path()
            path.move(to: .zero)
            path.addLine(to: CGPoint(x: size.width, y: 0))
            path.addLine(to: CGPoint(x: size.width, y: size.height))
            path.addLine(to: CGPoint(x: size.width / 2, y: size.height * 0.85))
            path.addLine(to: CGPoint(x: 0, y: size.height))
            path.closeSubpath()
            context.fill(path, with: .color(Color(red: 0.67, green: 0.28, blue: 0.21)))
        }.frame(width: 12, height: 27)
    }
}
