import EnzignCore
import Observation
import SwiftUI

/** One place on the shelf. A started book stands there twice: face out, and among the others. */
struct ShelfPlace: Equatable {
    let book: UUID
    let faceOut: Bool
}

/** The book in the reader's hands, shared by the shelf it leaves and the view that opens it. */
@MainActor
@Observable
final class BookPull {
    /** The gap in the shelf. */
    private(set) var place: ShelfPlace?
    private(set) var spot: ShelfSpot?
    /** The room for shelves, measured around everything that scrolls. */
    var width: CGFloat = 0
    /** The case steps back while this is true. */
    var away = false

    func take(_ place: ShelfPlace, from spot: ShelfSpot) {
        self.place = place
        self.spot = spot
        away = true
    }

    func forgetSpot() { spot = nil }

    func release() {
        place = nil
        spot = nil
        away = false
    }
}

/** A screen of shelves that goes dark and out of focus while a book is out. */
struct BookcaseScreen: ViewModifier {
    let pull: BookPull
    let bookIsOut: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { pull.width = $0 }
            .scaleEffect(pull.away && !reduceMotion ? 1.07 : 1)
            .blur(radius: pull.away ? 6 : 0)
            .overlay { Color.shade(pull.away ? 0.58 : 0).ignoresSafeArea().allowsHitTesting(false) }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.7), value: pull.away)
            .background { BookcaseBackdrop() }
            .allowsHitTesting(!bookIsOut)
            .accessibilityHidden(bookIsOut)
    }
}

struct ReaderBookshelves: View {
    let books: [ReaderBook]
    let pull: BookPull
    let listen: (ReaderBook) -> Void
    let open: (ReaderBook) -> Void

    private var inside: Double { Double(min(pull.width, Bookcase.widest) - 2 * Bookcase.post - 10) }

    /** Separate rows, so the lazy stack around them loads only the shelves on screen. */
    var body: some View {
        let started = ReaderListening.recent(books).map { ReaderSpine($0) }
        Group {
            if let latest = started.first {
                ListenBar(entry: latest) { listen(latest.book) }
                BookcaseBoard()
                BookcaseBay {
                    ViewThatFits(in: .horizontal) {
                        faces(started)
                        ScrollView(.horizontal) { faces(started) }.scrollIndicators(.hidden)
                    }
                }
                BookcaseBoard(title: "Continue reading")
            }
            if pull.width > 0 {
                ForEach(rows) { row in
                    VStack(spacing: 0) {
                        BookcaseBay { spines(row.books, leans: row.last && readerLastBookLeans(row.books, available: inside)) }
                        BookcaseBoard(title: row.title, repeated: row.index > 0)
                    }
                }
            }
        }
        .frame(maxWidth: Bookcase.widest)
        .frame(maxWidth: .infinity)
    }

    private struct Row: Identifiable {
        let id: String
        let title: String
        let index: Int
        let last: Bool
        let books: [ReaderSpine]
    }

    private var rows: [Row] {
        readerShelves(books).flatMap { shelf in
            let rows = readerShelfRows(shelf.books, available: inside)
            return rows.enumerated().map { index, books in
                Row(id: "\(shelf.id)-\(index)", title: shelf.title, index: index, last: index == rows.count - 1, books: books)
            }
        }
    }

    private func faces(_ entries: [ReaderSpine]) -> some View {
        HStack(alignment: .bottom, spacing: 17) {
            ForEach(entries, id: \.book.id) { entry in
                ShelvedBook(entry: entry, faceOut: true, lean: 0, pull: pull, open: open)
                    .frame(width: 98, height: 150)
                    .background(alignment: .topTrailing) {
                        SlipArt(entry: entry)
                            .frame(width: 31, height: 54)
                            .offset(x: -14, y: entry.volume == nil ? -22 : -34)
                            .opacity(pull.place == ShelfPlace(book: entry.book.id, faceOut: true) ? 0 : 1)
                            .accessibilityHidden(true)
                    }
            }
        }
        .padding(.horizontal, 14).padding(.top, 40).padding(.bottom, 6)
    }

    private func spines(_ row: [ReaderSpine], leans: Bool) -> some View {
        HStack(alignment: .bottom, spacing: 1) {
            ForEach(row, id: \.book.id) { entry in
                let lean = leans && entry == row.last ? -6.5 : 0
                ShelvedBook(entry: entry, faceOut: false, lean: lean, pull: pull, open: open)
                    .frame(width: CGFloat(readerSpineWidth(entry)), height: CGFloat(readerSpineHeight(entry)))
                    .padding(.leading, lean == 0 ? 0 : 20)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 5).padding(.bottom, 5)
    }
}

/** A book that is taken from exactly where it is drawn. */
private struct ShelvedBook: View {
    let entry: ReaderSpine
    let faceOut: Bool
    let lean: Double
    let pull: BookPull
    let open: (ReaderBook) -> Void

    var body: some View {
        let place = ShelfPlace(book: entry.book.id, faceOut: faceOut)
        GeometryReader { bounds in
            Button {
                pull.take(place, from: ShelfSpot(frame: bounds.frame(in: .global), faceOut: faceOut, lean: lean))
                open(entry.book)
            } label: {
                Group {
                    if faceOut {
                        FrontCoverArt(entry: entry).equatable()
                            .clipShape(.rect(topLeadingRadius: 2, bottomLeadingRadius: 2, bottomTrailingRadius: 5, topTrailingRadius: 5))
                            .shadow(color: .shade(0.8), radius: 5, x: 3, y: 5)
                    } else {
                        SpineArt(entry: entry).equatable()
                            .clipShape(.rect(topLeadingRadius: 4, bottomLeadingRadius: 1, bottomTrailingRadius: 1, topTrailingRadius: 4))
                    }
                }
                .contentShape(Rectangle())
                .rotationEffect(.degrees(lean), anchor: .bottomLeading)
            }
            .buttonStyle(.plain)
            .opacity(pull.place == place ? 0 : 1)
            .accessibilityLabel(faceOut ? "\(entry.book.title), \(entry.book.position.percent)% read" : entry.book.title)
        }
    }
}

private struct ListenBar: View {
    let entry: ReaderSpine
    let listen: () -> Void

    var body: some View {
        Button(action: listen) {
            HStack(spacing: 12) {
                Image(systemName: "play.fill")
                    .foregroundStyle(Color(hex: 0x1A1208))
                    .frame(width: 42, height: 42)
                    .background(Theme.gold, in: Circle())
                Text(entry.book.title).font(Theme.serif(17)).foregroundStyle(Theme.ivory).lineLimit(1)
                Spacer(minLength: 0)
                Text("\(entry.book.position.percent)%").font(.subheadline).monospacedDigit().foregroundStyle(Color(hex: 0xD8CBB6))
            }
            .padding(9).padding(.trailing, 5)
            .background {
                Canvas { context, size in
                    let brush = BookBrush(context: context, size: size)
                    brush.fill(Color(hex: 0x40261A))
                    brush.tile(.leather, width: 190, multiply: true)
                    brush.down([(0, .glow(0.2)), (0.5, .shade(0)), (1, .shade(0.35))])
                }
            }
            .clipShape(.rect(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Continue listening, \(entry.book.title), \(entry.book.position.percent)%")
        .padding(.horizontal, 22).padding(.vertical, 12)
    }
}
