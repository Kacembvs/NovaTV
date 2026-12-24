import XCTest
@testable import NovaTV

final class ExternalPlayerTests: XCTestCase {
    func testLaunchAddressesCarryTheWholeStreamAddress() throws {
        let stream = try XCTUnwrap(URL(string: "http://example.com:8080/movie/u/p/12.mkv?a=1&b=2"))
        let vlc = try XCTUnwrap(ExternalPlayer.vlc.launchURL(for: stream))
        XCTAssertEqual(vlc.scheme, "vlc-x-callback")
        XCTAssertEqual(URLComponents(url: vlc, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "url" }?.value,
                       stream.absoluteString)
        XCTAssertEqual(ExternalPlayer.outplayer.launchURL(for: stream)?.absoluteString, "outplayer://\(stream.absoluteString)")
    }
}
