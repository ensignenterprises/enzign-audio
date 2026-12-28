import Foundation

/** The flat pieces a book is drawn from, back to front. */
public enum BookFace: Int, CaseIterable, Sendable { case back, top, bottom, spine, page, cover, inside }

/**
 Where a book is, in points. (`x`, `y`) is the middle of the cover's hinge, angles are in degrees, and `hinge`
 is how far the cover is open. `lean` tips the book on the shelf.
 */
public struct BookPose: Equatable, Sendable {
    public var x, y, z, pitch, turn, scale, thickness: Double
    public var hinge = 0.0
    public var lean = 0.0

    func toward(_ other: BookPose, _ part: Double) -> BookPose {
        func mix(_ value: KeyPath<BookPose, Double>) -> Double {
            self[keyPath: value] + (other[keyPath: value] - self[keyPath: value]) * part
        }
        return BookPose(x: mix(\.x), y: mix(\.y), z: mix(\.z), pitch: mix(\.pitch), turn: mix(\.turn),
                        scale: mix(\.scale), thickness: mix(\.thickness), hinge: mix(\.hinge), lean: mix(\.lean))
    }
}

/** The place a book was taken from: its spine or, when it stood `faceOut`, its cover. */
public struct ShelfSpot: Equatable, Sendable {
    public var frame: CGRect
    public let faceOut: Bool
    public let lean: Double

    public init(frame: CGRect, faceOut: Bool, lean: Double = 0) {
        self.frame = frame
        self.faceOut = faceOut
        self.lean = lean
    }
}

/** How a perspective drawing maps a flat piece onto the screen: x, y and depth rows, for (u, v, 1). */
public struct BookProjection: Equatable, Sendable {
    public let rows: [Double]

    /** False once the piece has turned its back, so its picture must not be drawn. */
    public var facesReader: Bool {
        rows[0] * (rows[4] * rows[8] - rows[5] * rows[7])
            - rows[1] * (rows[3] * rows[8] - rows[5] * rows[6])
            + rows[2] * (rows[3] * rows[7] - rows[4] * rows[6]) > 0
    }

    /** Whether a point of the screen is on this piece, for a picture of `size`. */
    public func covers(_ point: CGPoint, size: CGSize) -> Bool {
        let (width, height) = (Double(size.width), Double(size.height))
        let corners = [map(0, 0), map(width, 0), map(width, height), map(0, height)]
        // Inside a piece that faces the reader, every edge has the point on the same side.
        guard facesReader else { return false }
        return corners.indices.allSatisfy { (index: Int) -> Bool in
            let from: CGPoint = corners[index]
            let to: CGPoint = corners[(index + 1) % corners.count]
            let across: CGFloat = (to.x - from.x) * (point.y - from.y)
            let down: CGFloat = (to.y - from.y) * (point.x - from.x)
            return across >= down
        }
    }

    public func map(_ u: Double, _ v: Double) -> CGPoint {
        let depth = rows[6] * u + rows[7] * v + rows[8]
        return CGPoint(x: (rows[0] * u + rows[1] * v + rows[2]) / depth, y: (rows[3] * u + rows[4] * v + rows[5]) / depth)
    }

    /** The same mapping for a piece that starts at (`u`, `v`). */
    public func shifted(_ u: Double, _ v: Double) -> BookProjection {
        var moved = rows
        for row in [0, 3, 6] { moved[row + 2] += rows[row] * u + rows[row + 1] * v }
        return BookProjection(rows: moved)
    }
}

/** Takes a book from its place on the shelf to the middle of the screen and opens it. */
public struct BookStage: Equatable, Sendable {
    public static let openSeconds = 2.24
    public static let closeSeconds = 1.08
    private static let coverSize = CGSize(width: 170, height: 262)
    /** On the shelf, pulled out, turned to the reader, open. */
    private static let steps = [0, 0.21, 0.55, 1]

    public let size: CGSize
    public let cover: CGSize
    public let centerY: Double
    public let thickness: Double
    private let unit: Double
    private let poses: [BookPose]

    public init(size: CGSize, spot: ShelfSpot?) {
        let unit = max(0.35, min(size.width > 700 ? 1.35 : 1.03, (size.width - 24) / 2 / Self.coverSize.width,
                                 (size.height - 190) / Self.coverSize.height))
        let cover = CGSize(width: Self.coverSize.width * unit, height: Self.coverSize.height * unit)
        let centerY = max(size.height * 0.41, cover.height / 2 + 66)
        let thickness = 40 * unit
        self.size = size
        self.unit = unit
        self.cover = cover
        self.centerY = centerY
        self.thickness = thickness

        let middle = CGRect(x: size.width / 2 - cover.width / 4, y: centerY - cover.height / 4,
                            width: cover.width / 2, height: cover.height / 2)
        let from = spot ?? ShelfSpot(frame: middle, faceOut: true)
        let scale = from.frame.height / cover.height
        // A leaning book turns around its bottom left corner.
        let angle = from.lean * .pi / 180
        let reach = from.faceOut ? 0 : from.frame.width
        let half = from.frame.height / 2
        let rest = BookPose(x: from.frame.minX + reach * cos(angle) + half * sin(angle),
                            y: from.frame.maxY + reach * sin(angle) - half * cos(angle),
                            z: 0, pitch: 0, turn: from.faceOut ? 0 : 90, scale: scale,
                            thickness: from.faceOut ? thickness : from.frame.width / scale, lean: from.lean)
        var out = rest
        out.y += from.faceOut ? -8 : 6
        out.z = from.faceOut ? 120 : 170
        out.pitch = from.faceOut ? 6 : -7
        out.turn = from.faceOut ? 0 : 84
        out.lean = 0
        let closed = BookPose(x: size.width / 2 - cover.width / 2 + 6, y: centerY, z: 0, pitch: 3, turn: 24,
                              scale: 1, thickness: thickness)
        var open = closed
        open.x = size.width / 2
        open.pitch = 7
        open.turn = 0
        open.hinge = 174
        poses = [rest, out, closed, open]
    }

    /** `time` runs from 0 on the shelf to 1 lying open. */
    public func pose(_ time: Double) -> BookPose {
        let at = min(max(time, 0), 1)
        let step = min(Self.steps.lastIndex { $0 <= at } ?? 0, Self.steps.count - 2)
        let part = (at - Self.steps[step]) / (Self.steps[step + 1] - Self.steps[step])
        // Starts quickly and settles slowly, like a hand.
        let eased = part * part * (3 - 2 * part) * (1 - part) + (1 - pow(1 - part, 3)) * part
        return poses[step].toward(poses[step + 1], eased)
    }

    public func pieceSize(_ face: BookFace) -> CGSize {
        switch face {
        case .top, .bottom: CGSize(width: cover.width, height: thickness)
        case .spine: CGSize(width: thickness, height: cover.height)
        default: cover
        }
    }

    /** Whether the book is under `point` right now. */
    public func holds(_ point: CGPoint, _ pose: BookPose) -> Bool {
        BookFace.allCases.contains { project($0, pose).covers(point, size: pieceSize($0)) }
    }

    /** Where `face` is drawn, for a picture of `pieceSize`. */
    public func project(_ face: BookFace, _ pose: BookPose) -> BookProjection {
        let w = Double(cover.width), h = Double(cover.height), t = pose.thickness
        let squeeze = t / thickness
        let hinge = pose.hinge * .pi / 180
        let (along, up) = (cos(hinge), sin(hinge))
        let inset = 4 * unit
        typealias Point = SIMD3<Double>
        // Each piece is a corner plus one step along its width and one down its height.
        let corner, across, down: Point
        switch face {
        case .back: (corner, across, down) = (Point(0, -h / 2, -t), Point(1, 0, 0), Point(0, 1, 0))
        case .top: (corner, across, down) = (Point(0, inset - h / 2, -t), Point(1 - inset / w, 0, 0), Point(0, 0, squeeze))
        case .bottom: (corner, across, down) = (Point(0, h / 2 - inset, 0), Point(1 - inset / w, 0, 0), Point(0, 0, -squeeze))
        case .spine: (corner, across, down) = (Point(0, -h / 2, -t), Point(0, 0, squeeze), Point(0, 1, 0))
        case .page:
            (corner, across, down) = (Point(0, inset - h / 2, -unit), Point(1 - inset / w, 0, 0), Point(0, 1 - 2 * inset / h, 0))
        case .cover: (corner, across, down) = (Point(0, -h / 2, 0), Point(along, 0, up), Point(0, 1, 0))
        case .inside: (corner, across, down) = (Point(w * along, -h / 2, w * up), Point(-along, 0, -up), Point(0, 1, 0))
        }
        let a = rotate(corner, pose), b = rotate(across, pose), c = rotate(down, pose)
        let eyeX = Double(size.width) / 2, eyeY = Double(size.height) * 0.4, distance = 1500.0
        let depth = [-b.z / distance, -c.z / distance, 1 - (a.z + pose.z) / distance]
        return BookProjection(rows: [
            b.x + eyeX * depth[0], c.x + eyeX * depth[1], a.x + pose.x - eyeX + eyeX * depth[2],
            b.y + eyeY * depth[0], c.y + eyeY * depth[1], a.y + pose.y - eyeY + eyeY * depth[2],
            depth[0], depth[1], depth[2],
        ])
    }

    private func rotate(_ point: SIMD3<Double>, _ pose: BookPose) -> SIMD3<Double> {
        let turn = pose.turn * .pi / 180, pitch = pose.pitch * .pi / 180, lean = pose.lean * .pi / 180
        let x = (point.x * cos(turn) + point.z * sin(turn)) * pose.scale
        let z = (point.z * cos(turn) - point.x * sin(turn)) * pose.scale
        let y = point.y * pose.scale
        let tilted = y * cos(pitch) - z * sin(pitch)
        return SIMD3(x * cos(lean) - tilted * sin(lean), x * sin(lean) + tilted * cos(lean), y * sin(pitch) + z * cos(pitch))
    }
}
