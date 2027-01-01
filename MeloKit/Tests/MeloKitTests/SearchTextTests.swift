import XCTest
@testable import MeloKit

final class SearchTextTests: XCTestCase {
    private let title = "Harvest Dawn (From \"The Elder Scrolls IV: Oblivion\")"

    func testParenthesesEtMotsSuivants() {
        for q in ["harvest", "Dawn", "Oblivion", "(from", "elder scrolls", "dawn oblivion", "oblivion soule", "ost", "obliv", "", " "] {
            XCTAssertTrue(SearchText(q).matches(title, "Jeremy Soule", "Oblivion [OST]"), q)
        }
        XCTAssertTrue(SearchText("oblivion").matches("Harvest Dawn (Oblivion)", "", ""))
        for q in ["skyrim", "harvest skyrim"] { XCTAssertFalse(SearchText(q).matches(title, "Jeremy Soule", "Oblivion [OST]"), q) }
    }

    func testAccentsEtEcritures() {
        XCTAssertTrue(SearchText("beyonce").matches("Déjà Vu (feat. JAY-Z)", "BEYONCÉ"))
        XCTAssertTrue(SearchText("DÉJÀ jay").matches("Deja Vu (feat. JAY-Z)"))
        XCTAssertTrue(SearchText("しずく").matches("Shizuku（しずく）"))
        XCTAssertTrue(SearchText("🎸").matches("Rock 🎸"))
        XCTAssertFalse(SearchText("🎸").matches("Jazz"))
    }
}
