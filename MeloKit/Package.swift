// swift-tools-version:6.0
import PackageDescription

// Cœur commun de MeloDyx sur les appareils Apple : YouTube Music, bibliothèque, playlists,
// historique, sauvegardes (même format que MeloDyx Android), synchronisation et DomoTech.
// Sans interface : testé sur le Mac avec `swift test`.
let package = Package(
    name: "MeloKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "MeloKit", targets: ["MeloKit"])],
    targets: [
        .target(name: "MeloKit", resources: [.copy("Resources/po_token.html"), .copy("Resources/ejs-lib.min.js"), .copy("Resources/ejs-core.min.js")], swiftSettings: [.swiftLanguageMode(.v5)]),
        .testTarget(name: "MeloKitTests", dependencies: ["MeloKit"], swiftSettings: [.swiftLanguageMode(.v5)]),
    ]
)
