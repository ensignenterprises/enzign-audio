import Foundation

/**
 * The library engine inside this app, which plays imported files without a
 * server (ADR 0020). Its address and credential change at every start, so
 * they are never saved. Starting it reads the disk: do that off the main actor.
 */
public protocol LocalEngine: Sendable {
    /** Starts the engine, or returns the running one's connection. */
    func open() throws -> LANConnection
    /**
     * Listens again after iOS suspended the app, which can close its socket.
     * False means the port is taken, and the engine must be closed and opened.
     */
    func resume() -> Bool
    func close()
    /** Closes the engine and deletes its files, playlists and saved places. */
    func deleteLibrary() throws
    /** Finishes a deletion that the app was closed during. */
    func sweep()
}
