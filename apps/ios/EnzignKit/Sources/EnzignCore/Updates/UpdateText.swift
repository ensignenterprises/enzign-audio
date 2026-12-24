/** What to tell people about the server's update. Keep in step with UpdateText.kt. */
extension ServerUpdates {
    public var headline: String {
        if !supported || update?.state == .off { return "This server can’t update itself yet." }
        if !answering {
            return installing ? "The server is restarting. This can take a few minutes." : "Your server isn’t answering."
        }
        guard let update else { return "Looking for a new version…" }
        let version = update.version ?? ""
        switch update.state {
        case .off, .checking: return "Looking for a new version…"
        case .available: return "Version \(version) is ready."
        case .current: return "Your server is up to date."
        case .installing:
            switch update.step {
            case "downloading": return "Downloading version \(version)…"
            case "backing-up": return "Backing up the server…"
            case "testing": return "Trying the new version…"
            case "restarting": return "Restarting the server…"
            case "rolling-back": return "Going back to the previous version…"
            default: return "Updating the server…"
            }
        case .unknown:
            switch update.problem {
            case nil: return "Looking for a new version…"
            case "not-verified": return "The newest version couldn’t be verified, so the server refused it."
            case "not-set-up": return "This server is set to a fixed version, so it gets no updates."
            default: return "The server couldn’t look for a new version. Try again later."
            }
        }
    }

    /** Explains an update that didn't work, until another one does. */
    public var setback: String? {
        guard !busy, let last = update?.last else { return nil }
        switch last.outcome {
        case "installed": return nil
        case "rolled-back":
            return "Version \(last.version) didn’t work, so the server went back to the one before. Nothing was lost."
        default: return "The update to \(last.version) couldn’t start. Nothing was changed."
        }
    }
}
