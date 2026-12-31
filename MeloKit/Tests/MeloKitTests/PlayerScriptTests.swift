import XCTest
@testable import MeloKit

final class PlayerScriptTests: XCTestCase {

    /// Mini-lecteur de même forme que celui de YouTube : le décodeur embarqué trouve la fonction et l'exécute.
    func testSolvesPlayer() throws {
        let player = """
        var _yt_player={};(function(g){var window=this;/* x */
        var U;U=function(a){this.u=a;this.p={}};U.prototype.set=function(k,v){this.p[k]=v};U.prototype.get=function(k){return this.p[k]};U.prototype.clone=function(){return this};
        U.prototype.go=function(){if(this.p.n)this.p.n=this.p.n.split("").reverse().join("")};
        var AP;AP=function(a,b,c){a=new U(a,!0);a.set("alr","yes");c&&(c=decodeURIComponent(c),a.set(b,encodeURIComponent(c.slice(3))));return a};
        var cfg={signatureTimestamp:20802001};
        })(_yt_player);
        """
        let p = try PlayerScript(hash: "essai", solved: PlayerScript.solve(player))
        XCTAssertEqual(p.signatureTimestamp, 20802001)
        XCTAssertEqual(try p.transformN("abc"), "cba")
        XCTAssertEqual(try p.decipher("xyzAE0=="), "AE0==")
        XCTAssertThrowsError(try PlayerScript(hash: "x", solved: "abîmé"))
        XCTAssertThrowsError(try PlayerScript.solve("var a=1;"))
    }
}
