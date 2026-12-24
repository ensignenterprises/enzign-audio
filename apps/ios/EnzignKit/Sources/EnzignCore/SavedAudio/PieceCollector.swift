import Foundation

/**
 * Collects a track's pieces as bytes arrive. A player can drop a request and
 * go on with another from the same byte, so a piece may come from several.
 */
public struct PieceCollector {
    /** A player reads in one or two places at a time. */
    private static let unfinished = 4

    private let track: TrackPieces
    private let version: TrackVersion
    private var pieces: [(number: Int64, data: Data)] = []

    public init(track: TrackPieces, version: TrackVersion) {
        self.track = track
        self.version = version
    }

    public mutating func add(_ data: Data, at offset: Int64) {
        var position = offset
        var rest = data
        while !rest.isEmpty {
            let number = position / TrackPieces.pieceSize
            let within = Int(position % TrackPieces.pieceSize)
            let step = rest.prefix(Int(TrackPieces.pieceSize) - within)
            collect(step, number, within)
            position += Int64(step.count)
            rest = rest.dropFirst(step.count)
        }
    }

    /** Bytes count only right after the ones already here. */
    private mutating func collect(_ bytes: Data, _ number: Int64, _ within: Int) {
        var piece = (number: number, data: Data())
        if let known = pieces.firstIndex(where: { $0.number == number }) { piece = pieces.remove(at: known) }
        let overlap = piece.data.count - within
        if overlap >= 0, overlap < bytes.count { piece.data.append(bytes.dropFirst(overlap)) }
        if Int64(piece.data.count) == version.pieceLength(number) {
            track.save(version, number, piece.data)
        } else if !piece.data.isEmpty {
            pieces.append(piece)
            if pieces.count > Self.unfinished { pieces.removeFirst() }
        }
    }
}
