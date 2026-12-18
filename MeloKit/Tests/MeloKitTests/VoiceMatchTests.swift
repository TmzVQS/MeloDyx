import XCTest
@testable import MeloKit

final class VoiceMatchTests: XCTestCase {
    private let lists = ["Favoris", "80s", "Rock 80s", "Rock", "OST", "OST (jeux)", "Années 90", "Électro", "Été 2010s"]
    private func find(_ q: String) -> [String] { VoiceMatch.best(q, in: lists) { [$0] } }

    func testExactSpoken() {
        XCTAssertEqual(find("ma playlist 80s"), ["80s"])
        XCTAssertEqual(find("années quatre-vingts"), ["80s"])
        XCTAssertEqual(find("80's"), ["80s"])
        XCTAssertEqual(find("Rock années 80"), ["Rock 80s"])
        XCTAssertEqual(find("rock 80"), ["Rock 80s"])
        XCTAssertEqual(find("rock"), ["Rock"])
        XCTAssertEqual(find("O.S.T."), ["OST"])
        XCTAssertEqual(find("ost jeux"), ["OST (jeux)"])
        XCTAssertEqual(find("les années quatre-vingt-dix"), ["Années 90"])
        XCTAssertEqual(find("electro"), ["Électro"])
        XCTAssertEqual(find("été 2010"), ["Été 2010s"])
    }

    func testApproximateAndUnknown() {
        XCTAssertEqual(find("favori").first, "Favoris")
        XCTAssertEqual(find("zouk"), [])
        XCTAssertEqual(find(""), [])
    }

    func testTitleAndArtist() {
        let songs = [("Africa", "Toto"), ("Africa", "Rose Laurens"), ("Rosanna", "Toto")]
        let r = VoiceMatch.best("Africa de Toto", in: songs) { [$0.0, $0.0 + " " + $0.1] }
        XCTAssertEqual(r.count, 1)
        XCTAssertEqual(r.first?.1, "Toto")
        XCTAssertEqual(VoiceMatch.best("Rosanna", in: songs) { [$0.0] }.first?.1, "Toto")
    }

    func testSynonyms() {
        XCTAssertEqual(VoiceMatch.synonyms("Rock 80s"), ["Rock années 80", "Rock 80"])
        XCTAssertEqual(VoiceMatch.synonyms("Années 90"), ["années 90s"])
        XCTAssertEqual(VoiceMatch.synonyms("OST"), [])
    }
}
