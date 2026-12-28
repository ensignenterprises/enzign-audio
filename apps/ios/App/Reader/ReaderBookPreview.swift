import EnzignCore
import SwiftUI

/** Moves the book between the shelf (0) and lying open (1), and can turn around halfway. */
struct BookClock: Equatable {
    private var from = 0.0
    private(set) var target = 0.0
    private var start = Date.distantPast
    private(set) var duration = 0.0
    private(set) var resting = true

    func time(at date: Date) -> Double {
        guard !resting, duration > 0 else { return target }
        let part = min(max(date.timeIntervalSince(start) / duration, 0), 1)
        return from + (target - from) * part
    }

    mutating func move(to target: Double, fullDuration: Double, at date: Date = Date()) {
        from = time(at: date)
        self.target = target
        start = date
        duration = fullDuration * abs(target - from)
        resting = duration == 0
    }

    mutating func rest() { resting = true }
}

/** A book taken off the shelf. It opens while its text is still loading. */
struct ReaderBookPreview: View {
    let book: ReaderBook
    let source: ReaderOrigin
    let model: ReaderModel
    let pull: BookPull
    let close: () -> Void
    var remove: (() -> Void)?
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var session = ReaderSession()
    @State private var clock = BookClock()
    @State private var closing = false
    @State private var reading = false
    @State private var listen = false
    @State private var confirmRemove = false

    private var opened: Bool { clock.resting && clock.target == 1 }

    var body: some View {
        let entry = ReaderSpine(book)
        GeometryReader { bounds in
            let stage = stage(bounds)
            ZStack(alignment: .topLeading) {
                Color.clear.contentShape(Rectangle())
                    .onTapGesture { point in
                        if !stage.holds(point, stage.pose(clock.time(at: Date()))) { putBack() }
                    }
                    .accessibilityHidden(true)
                TimelineView(.animation(paused: clock.resting)) { tick in
                    HeldBook(entry: entry, session: session, stage: stage, pose: stage.pose(clock.time(at: tick.date)))
                }
                .allowsHitTesting(false)
                .accessibilityHidden(true)
                Color.clear
                    .frame(width: stage.cover.width * 2, height: stage.cover.height)
                    .allowsHitTesting(false)
                    .accessibilityElement()
                    .accessibilityLabel(summary)
                    .position(x: bounds.size.width / 2, y: stage.centerY)
                actions
                    .frame(maxWidth: .infinity)
                    .offset(y: stage.centerY + stage.cover.height / 2 + 34)
                    .opacity(opened ? 1 : 0)
                    .animation(.easeOut(duration: 0.3), value: opened)
            }
        }
        // After a rotation the gap in the shelf is elsewhere; the book then goes back to the middle.
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { old, new in
            if old > 0, old != new { pull.forgetSpot() }
        }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button("Back to shelf", systemImage: "chevron.left", action: putBack)
            }
            if remove != nil {
                ToolbarItem(placement: .primaryAction) {
                    Button("Remove book", systemImage: "trash") { confirmRemove = true }
                }
            }
        }
        .confirmationDialog("Remove this copy from the device?", isPresented: $confirmRemove) {
            Button("Remove book", role: .destructive) {
                if app.narrator.session?.origin?.matches(source) == true { app.narrator.stop() }
                remove?()
                close()
            }
        }
        .navigationDestination(isPresented: $reading) {
            ReaderPageView(model: model, source: source, session: session, listenOnOpen: listen)
        }
        .task { await open() }
        .task { await load() }
    }

    private func stage(_ bounds: GeometryProxy) -> BookStage {
        let origin = bounds.frame(in: .global).origin
        var spot = pull.spot
        spot?.frame = pull.spot?.frame.offsetBy(dx: -origin.x, dy: -origin.y) ?? .zero
        return BookStage(size: bounds.size, spot: spot)
    }

    private var summary: String {
        var parts = [book.title]
        if let document = session.document {
            if let author = document.author { parts.append(author) }
            parts.append("\(document.chapters.count) chapters")
        }
        if book.lastOpened != .distantPast { parts.append("\(session.percent)% read") }
        return parts.joined(separator: ", ")
    }

    @ViewBuilder
    private var actions: some View {
        if let failure = session.failure {
            VStack(spacing: 12) {
                Text(failure).foregroundStyle(Theme.error).multilineTextAlignment(.center)
                Button("Try again") { Task { await load() } }
            }.padding(.horizontal, 24)
        } else {
            HStack(spacing: 12) {
                Button { read(aloud: true) } label: {
                    Label(session.document != nil && session.percent == 100 ? "Listen again" : "Listen", systemImage: "play.fill")
                }
                .buttonStyle(.borderedProminent).tint(Theme.gold).foregroundStyle(Color(hex: 0x1A1208))
                Button { read(aloud: false) } label: { Label("Read", systemImage: "book") }
                    .buttonStyle(.bordered).tint(Theme.ivory)
            }
            .controlSize(.large)
            .disabled(!opened || session.document == nil)
        }
    }

    private func read(aloud: Bool) {
        listen = aloud
        reading = true
    }

    private func open() async {
        // Coming back from the pages, the book still lies open.
        guard clock.target == 0, !closing else { return }
        clock.move(to: 1, fullDuration: reduceMotion ? 0 : BookStage.openSeconds)
        try? await Task.sleep(for: .seconds(clock.duration))
        if !closing { clock.rest() }
    }

    private func putBack() {
        guard !closing else { return }
        closing = true
        pull.away = false
        clock.move(to: 0, fullDuration: reduceMotion ? 0 : BookStage.closeSeconds)
        let wait = clock.duration
        Task {
            try? await Task.sleep(for: .seconds(wait))
            clock.rest()
            close()
        }
    }

    private func load() async {
        if let active = app.narrator.session, active.origin?.matches(source) == true, !active.conflict {
            session = active
        } else {
            await session.open(source, model: model)
        }
    }
}

/** Draws every side of the book that faces the reader. */
struct HeldBook: View {
    let entry: ReaderSpine
    let session: ReaderSession
    let stage: BookStage
    let pose: BookPose

    var body: some View {
        ZStack(alignment: .topLeading) {
            shadow
            ForEach(BookFace.allCases, id: \.rawValue) { face in
                let size = stage.pieceSize(face)
                let projection = stage.project(face, pose)
                piece(face)
                    .frame(width: size.width, height: size.height)
                    .projectionEffect(ProjectionTransform(projection))
                    .opacity(projection.facesReader ? 1 : 0)
                if face == .page {
                    // The ribbon hangs out below the pages.
                    RibbonArt().equatable()
                        .frame(width: stage.cover.width * 0.048, height: stage.cover.height * 0.13)
                        .projectionEffect(ProjectionTransform(projection.shifted(stage.cover.width * 0.58, stage.cover.height * 0.965)))
                        .opacity(projection.facesReader ? 1 : 0)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    @ViewBuilder
    private func piece(_ face: BookFace) -> some View {
        switch face {
        case .back: BoardArt(entry: entry).equatable()
        case .top, .bottom: PageEdgesArt().equatable()
        case .spine: SpineArt(entry: entry).equatable()
        case .page:
            PageArt(entry: entry, author: session.document?.author, chapters: session.document?.chapters.count,
                    percent: entry.book.lastOpened == .distantPast ? nil : session.document == nil ? entry.book.position.percent : session.percent)
                .equatable()
        case .cover: CoverArt(entry: entry).equatable()
        case .inside: InsideCoverArt(entry: entry).equatable()
        }
    }

    private var shadow: some View {
        let width = stage.cover.width * (1.3 + 0.9 * pose.hinge / 174)
        return Ellipse()
            .fill(RadialGradient(colors: [.shade(0.8), .shade(0)], center: .center, startRadius: 0, endRadius: width / 2))
            .frame(width: width, height: width)
            .scaleEffect(y: 0.16)
            .position(x: stage.size.width / 2, y: stage.centerY + stage.cover.height * 0.53)
            .opacity(max(0, 1 - abs(pose.y - stage.centerY) / stage.size.height))
    }
}

/** The back board, seen around the pages. */
private struct BoardArt: View, Equatable {
    let entry: ReaderSpine

    var body: some View {
        Canvas { context, size in
            BookBrush(context: context, size: size).binding(BookLook(entry.name), tile: size.width * 1.3)
        }
    }
}

extension ProjectionTransform {
    init(_ projection: BookProjection) {
        self.init()
        let rows = projection.rows.map { CGFloat($0) }
        (m11, m21, m31) = (rows[0], rows[1], rows[2])
        (m12, m22, m32) = (rows[3], rows[4], rows[5])
        (m13, m23, m33) = (rows[6], rows[7], rows[8])
    }
}
