import EnzignAPI

/** Whether this app and the paired server are close enough in age to work together, if the server answers. */
public enum ServerFit: Sendable {
    case ok, serverTooOld, appTooOld, noAnswer

    /**
     * The server's `apiRevision` this app needs. Raise it, here and in
     * ServerFit.kt, when the app starts to depend on something an older server
     * lacks. 0 also accepts servers from before they reported a revision.
     */
    static let neededRevision = 0

    public init(_ info: Components.Schemas.SystemInfo) { self.init(info, needed: Self.neededRevision) }

    init(_ info: Components.Schemas.SystemInfo, needed: Int) {
        if !info.apiVersions.contains("v1") {
            self = .appTooOld
        } else {
            self = (info.apiRevision ?? 0) < needed ? .serverTooOld : .ok
        }
    }

    /** What to tell this person; only an owner can update the server. */
    public func message(owner: Bool) -> String? {
        switch self {
        case .ok, .noAnswer: nil
        case .appTooOld: "This app is too old for your server. Update the app to keep using it."
        case .serverTooOld:
            "Your server is older than this app, so some features won’t work. "
                + (owner ? "Update the server to fix this." : "Ask its owner to update it.")
        }
    }
}
