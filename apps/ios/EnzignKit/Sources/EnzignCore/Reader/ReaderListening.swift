import Foundation

public enum ReaderListening {
    public static let recommended = ["kokoro:af_heart", "kokoro:am_michael"]

    public static func preferred(in available: [String], saved: String?) -> String? {
        if let saved, available.contains(saved) { return saved }
        return recommended.first(where: available.contains) ?? available.first
    }

    public static func recent(_ books: [ReaderBook]) -> [ReaderBook] {
        Array(books.filter { $0.lastOpened != .distantPast && $0.position.percent < 100 }
            .sorted { $0.lastOpened > $1.lastOpened }.prefix(6))
    }
}
