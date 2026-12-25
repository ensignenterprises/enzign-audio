import Foundation

/** What someone chose: files on their own, or a folder with everything inside. */
public struct AudioPick: Sendable {
    public let files: [any UploadSource]
    /** Names the chosen folder the same way every time. Nil for files chosen on their own. */
    public let folder: String?
    /** Names of files the folder lists but iCloud hasn't downloaded. */
    public let inCloud: [String]

    public init(files: [any UploadSource], folder: String? = nil, inCloud: [String] = []) {
        self.files = files
        self.folder = folder
        self.inCloud = inCloud
    }

    /** Only the files with one of [extensions], without the hidden ones a Mac leaves on other disks. */
    func audio(_ extensions: [String]) -> AudioPick {
        let audio = files
            .filter { !$0.name.hasPrefix(".") && extensions.contains(UploadNames.fileExtension($0.name)) }
            .sorted { ($0.folders + [$0.name]).joined(separator: "/")
                .localizedStandardCompare(($1.folders + [$1.name]).joined(separator: "/")) == .orderedAscending }
        return AudioPick(files: audio, folder: folder, inCloud: inCloud)
    }
}
