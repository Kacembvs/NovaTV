import Foundation

/// Keeps automatic refreshes away from the moments when they would be felt: right after the app
/// opens, and while a video plays. Manual refreshes ignore it. Same role as Android's RefreshGate, with
/// a shorter quiet period: iOS only refreshes while the app is open, and sessions are shorter than on a TV.
@MainActor
enum RefreshGate {
    private static let quietPeriod: TimeInterval = 20
    private static let openedAt = Date()
    private static var players = Set<ObjectIdentifier>()

    static func appOpened() { _ = openedAt }
    static func playerStarted(_ player: AnyObject) { players.insert(ObjectIdentifier(player)) }
    static func playerStopped(_ player: AnyObject) { players.remove(ObjectIdentifier(player)) }

    static func awaitIdle() async throws {
        while !players.isEmpty || Date().timeIntervalSince(openedAt) < quietPeriod {
            try await Task.sleep(nanoseconds: 3_000_000_000)
        }
    }
}
