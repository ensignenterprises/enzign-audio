import EnzignCore
import SwiftUI

struct ReaderBookPreview: View {
    let book: ReaderBook
    let source: ReaderOrigin
    let model: ReaderModel
    let close: () -> Void
    var remove: (() -> Void)?
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var session = ReaderSession()
    @State private var opened = false
    @State private var reading = false
    @State private var listen = false
    @State private var confirmRemove = false

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                GeometryReader { bounds in
                    let width = bounds.size.width / 2
                    HStack(spacing: 0) {
                        Color.clear.frame(width: width)
                        titlePage.frame(width: width)
                    }
                    .overlay(alignment: .trailing) {
                        ReaderBookCover(book: book)
                            .frame(width: width)
                            .rotation3DEffect(.degrees(opened ? -177 : 0), axis: (x: 0, y: 1, z: 0), anchor: .leading)
                            .offset(x: opened ? 0 : width * 0.24, y: opened ? 0 : width * 0.15)
                    }
                }.aspectRatio(1.42, contentMode: .fit).frame(maxWidth: 460)
                if let failure = session.failure {
                    Text(failure).foregroundStyle(Theme.error)
                    Button("Try again") { Task { await load() } }
                } else if session.document == nil {
                    ProgressView()
                } else {
                    Button {
                        listen = true
                        reading = true
                    } label: {
                        Label(session.percent == 100 ? "Listen again" : book.lastOpened == .distantPast ? "Listen" : "Continue listening",
                              systemImage: "play.fill")
                    }
                    .buttonStyle(.borderedProminent).disabled(!opened)
                    Button(book.lastOpened == .distantPast ? "Start reading" : "Continue reading") {
                        listen = false
                        reading = true
                    }
                    .buttonStyle(.bordered).disabled(!opened)
                }
            }.padding(24)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
        .navigationBarBackButtonHidden()
        .navigationTitle(book.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Back to shelf", systemImage: "chevron.left", action: dismiss)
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
        .task {
            if reduceMotion { opened = true }
            else { withAnimation(.easeInOut(duration: 0.54)) { opened = true } }
            await load()
        }
    }

    private var titlePage: some View {
        let paper = Color(red: 0.94, green: 0.89, blue: 0.80)
        let ink = Color(red: 0.22, green: 0.16, blue: 0.12)
        return VStack(spacing: 12) {
            Text(book.title).font(Theme.serif(22)).lineLimit(4)
            if let document = session.document {
                if let author = document.author { Text(author).font(Theme.serif(15)).lineLimit(2) }
                Text("\(document.chapters.count) chapters").font(.caption)
            }
            if book.lastOpened != .distantPast {
                Text("\(session.percent)% read").font(.caption)
            }
        }
        .multilineTextAlignment(.center)
        .padding(12)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .foregroundStyle(ink)
        .background(LinearGradient(colors: [paper.opacity(0.82), paper], startPoint: .leading, endPoint: .trailing))
        .clipShape(.rect(bottomTrailingRadius: 8, topTrailingRadius: 8))
    }

    private func dismiss() {
        if reduceMotion { close() }
        else {
            withAnimation(.easeInOut(duration: 0.25)) { opened = false } completion: { close() }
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
