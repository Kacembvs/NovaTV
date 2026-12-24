import UIKit

/// Third-party players that can open a stream URL directly.
enum ExternalPlayer: String, CaseIterable, Identifiable, Codable {
    case vlc, outplayer, infuse

    var id: String { rawValue }

    var name: String {
        switch self {
        case .vlc: return "VLC"
        case .outplayer: return "Outplayer"
        case .infuse: return "Infuse"
        }
    }

    var appStoreURL: URL {
        switch self {
        case .vlc: return URL(string: "https://apps.apple.com/app/id650377962")!
        case .outplayer: return URL(string: "https://apps.apple.com/app/id1449923287")!
        case .infuse: return URL(string: "https://apps.apple.com/app/id1136220934")!
        }
    }

    func launchURL(for stream: URL) -> URL? {
        let encoded = XtreamURLs.encode(stream.absoluteString)
        switch self {
        case .vlc: return URL(string: "vlc-x-callback://x-callback-url/stream?url=\(encoded)")
        case .outplayer: return URL(string: "outplayer://\(stream.absoluteString)")
        case .infuse: return URL(string: "infuse://x-callback-url/play?url=\(encoded)")
        }
    }

    /// Opens the stream, or the App Store page when iOS reports that no app could open it.
    ///
    /// Never asks `canOpenURL` first: it depends on the Info.plist of the app iOS really launched. Inside
    /// LiveContainer that is the container, so installed players were reported missing.
    @MainActor
    func open(_ stream: URL) {
        let store = appStoreURL
        guard let url = launchURL(for: stream) else {
            UIApplication.shared.open(store)
            return
        }
        UIApplication.shared.open(url, options: [:]) { opened in
            if !opened { UIApplication.shared.open(store) }
        }
    }
}
