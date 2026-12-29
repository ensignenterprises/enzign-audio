import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/** Where the buttons are. The ones other than `standard` feel like other reading apps. */
public enum ReaderLayout: String, Codable, CaseIterable, Sendable {
    case standard, right, left, bottom

    public var isSide: Bool { self == .right || self == .left }

    /** What a tap does at `part` of the width of the page: true and false turn it, nil shows or hides the controls. */
    public func turn(at part: CGFloat) -> Bool? {
        guard self != .standard else { return nil }
        return part < 0.22 ? false : part > 0.78 ? true : nil
    }
}
