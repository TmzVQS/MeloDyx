import AVFoundation
import CryptoKit
import Foundation
import ImageIO
import MeloKit
import SwiftUI
import UIKit

/// Pochettes : images en ligne (gardées en cache), pochettes intégrées aux fichiers, pochettes choisies
/// pour une playlist ou un morceau.
@MainActor
final class Covers {
    private let memory = NSCache<NSString, UIImage>()
    let cacheFolder: URL
    let customFolder: URL
    unowned let app: AppModel
    private var version = 0

    init(app: AppModel, cacheFolder: URL, dataFolder: URL) {
        self.app = app
        self.cacheFolder = cacheFolder
        customFolder = dataFolder.appendingPathComponent("pochettes", isDirectory: true)
        try? FileManager.default.createDirectory(at: cacheFolder, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: customFolder, withIntermediateDirectories: true)
        // Images décodées, comptées en octets : avant, 400 pochettes de 600 px pouvaient occuper plus de 500 Mo
        memory.totalCostLimit = 64 * 1024 * 1024
    }

    /// Lit et décode une image hors du fil principal, réduite à `maxPixel` (jamais agrandie) : le défilement d'une
    /// liste ne décode plus de grandes pochettes pendant l'affichage.
    nonisolated static func decode(_ data: Data, maxPixel: Int) -> UIImage? {
        guard let src = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        let opts: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                     kCGImageSourceThumbnailMaxPixelSize: maxPixel,
                                     kCGImageSourceCreateThumbnailWithTransform: true,
                                     kCGImageSourceShouldCacheImmediately: true]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }

    nonisolated static func decodeFile(_ url: URL, maxPixel: Int) async -> UIImage? {
        await Task.detached(priority: .userInitiated) {
            guard let d = try? Data(contentsOf: url) else { return nil }
            return decode(d, maxPixel: maxPixel)
        }.value
    }

    private func remember(_ img: UIImage, _ key: String) {
        let cost = Int(img.size.width * img.size.height * img.scale * img.scale * 4)
        memory.setObject(img, forKey: key as NSString, cost: cost)
    }

    /// Taille par défaut (grand lecteur, écran verrouillé, couleurs).
    nonisolated static let large = 1200

    // MARK: - Couleurs (fond du lecteur)

    private var palettes: [String: [Color]] = [:]

    /// Deux couleurs tirées de la pochette (haut et bas), assombries pour que le texte blanc reste lisible.
    /// Calculées une fois par morceau, sur une image réduite à 8 × 8 points.
    func palette(for song: Song, local: LocalTrack?) async -> [Color]? {
        if let p = palettes[song.id] { return p }
        guard let img = await image(for: song, local: local) else { return nil }
        return palette(key: song.id, image: img)
    }

    /// Couleurs d'une page d'album ou de playlist (pochette en ligne ou choisie).
    func palette(url: String?, playlistID: String?) async -> [Color]? {
        let key = playlistID.map { "pl:" + $0 } ?? url.map { "url:" + $0 }
        guard let key else { return nil }
        if let p = palettes[key] { return p }
        let img: UIImage?
        if let playlistID {
            // Pochette choisie, sinon la mosaïque des pochettes de la playlist (comme à l'écran)
            if let c = customPlaylist(playlistID) { img = c } else { img = await app.playlistMosaic(playlistID) }
        } else { img = await image(url: url) }
        guard let img else { return nil }
        return palette(key: key, image: img)
    }

    private func palette(key: String, image img: UIImage) -> [Color]? {
        guard let cg = img.cgImage else { return nil }
        let n = 8
        var px = [UInt8](repeating: 0, count: n * n * 4)
        guard let ctx = CGContext(data: &px, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        ctx.interpolationQuality = .medium
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: n, height: n))
        func average(rows: Range<Int>) -> Color {
            var r = 0.0, g = 0.0, b = 0.0, c = 0.0
            for y in rows { for x in 0..<n { let i = (y * n + x) * 4; r += Double(px[i]); g += Double(px[i + 1]); b += Double(px[i + 2]); c += 1 } }
            var h: CGFloat = 0, s: CGFloat = 0, v: CGFloat = 0, a: CGFloat = 0
            UIColor(red: r / c / 255, green: g / c / 255, blue: b / c / 255, alpha: 1).getHue(&h, saturation: &s, brightness: &v, alpha: &a)
            return Color(hue: Double(h), saturation: Double(min(1, s * 1.15)), brightness: Double(min(0.55, max(0.18, v * 0.75))))
        }
        // Rangées du haut de l'image (CGContext : y vers le haut)
        let p = [average(rows: n / 2..<n), average(rows: 0..<n / 2)]
        palettes[key] = p
        if palettes.count > 50 { palettes.removeAll() }
        return p
    }

    static func key(_ s: String) -> String { Insecure.SHA1.hash(data: Data(s.utf8)).map { String(format: "%02x", $0) }.joined() }

    // MARK: - Images en ligne

    func image(url: String?, maxPixel: Int = Covers.large) async -> UIImage? {
        guard let url, let u = URL(string: url) else { return nil }
        let k = Self.key(url)
        let mk = k + "@\(maxPixel)"
        if let m = memory.object(forKey: mk as NSString) { return m }
        let file = cacheFolder.appendingPathComponent(k)
        if let img = await Self.decodeFile(file, maxPixel: maxPixel) {
            remember(img, mk); return img
        }
        guard let (d, resp) = try? await URLSession.shared.data(from: u), (resp as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        guard let img = await Task.detached(priority: .userInitiated, operation: { () -> UIImage? in
            guard let img = Self.decode(d, maxPixel: maxPixel) else { return nil }
            try? d.write(to: file)
            return img
        }).value else { return nil }
        remember(img, mk)
        return img
    }

    // MARK: - Morceaux

    /// Pochette d'un morceau : choisie par l'utilisateur, intégrée au fichier, ou en ligne.
    func image(for song: Song, local: LocalTrack?, maxPixel: Int = Covers.large) async -> UIImage? {
        if let local {
            if hasCustomTrack(local.fileName), let c = await custom(trackCoverURL(local.fileName), maxPixel: maxPixel) { return c }
            if let e = await embedded(local, maxPixel: maxPixel) { return e }
            if let u = local.thumbnailUrl { return await image(url: u, maxPixel: maxPixel) }
        }
        return await image(url: song.thumbnailUrl, maxPixel: maxPixel)
    }

    /// Fichiers sans pochette intégrée : retenus pour ne pas relire leurs métadonnées à chaque affichage.
    private var withoutEmbedded = Set<String>()

    func embedded(_ t: LocalTrack, maxPixel: Int = Covers.large) async -> UIImage? {
        let k = "emb:" + t.fileName + "@\(maxPixel)"
        if let m = memory.object(forKey: k as NSString) { return m }
        if withoutEmbedded.contains(t.fileName) { return nil }
        let asset = AVURLAsset(url: app.library.url(of: t))
        guard let md = try? await asset.load(.commonMetadata) else { return nil }
        for m in md where m.commonKey == .commonKeyArtwork {
            if let d = try? await m.load(.dataValue),
               let img = await Task.detached(priority: .userInitiated, operation: { Self.decode(d, maxPixel: maxPixel) }).value {
                remember(img, k)
                return img
            }
        }
        withoutEmbedded.insert(t.fileName)
        return nil
    }

    /// Pochette carrée (JPEG) à intégrer au fichier : une vignette de vidéo 16:9 est recadrée au centre.
    func squareArtwork(from url: String?) async -> Data? {
        guard let img = await image(url: url) else { return nil }
        let side = min(img.size.width, img.size.height)
        let rect = CGRect(x: (img.size.width - side) / 2, y: (img.size.height - side) / 2, width: side, height: side)
        // Échelle 1 : sans ça l'image faisait 3 fois la taille voulue (2 400 px), dans chaque fichier
        let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = true
        let r = UIGraphicsImageRenderer(size: CGSize(width: min(side, 800), height: min(side, 800)), format: f)
        let out = r.image { _ in img.draw(in: CGRect(x: -rect.minX * min(side, 800) / side, y: -rect.minY * min(side, 800) / side,
                                                   width: img.size.width * min(side, 800) / side, height: img.size.height * min(side, 800) / side)) }
        return out.jpegData(compressionQuality: 0.88)
    }

    // MARK: - Pochettes choisies

    func playlistCoverURL(_ id: String) -> URL { customFolder.appendingPathComponent("playlist-\(Self.key(id)).jpg") }
    func trackCoverURL(_ fileName: String) -> URL { customFolder.appendingPathComponent("morceau-\(Self.key(fileName)).jpg") }

    func customPlaylist(_ id: String) -> UIImage? { load(playlistCoverURL(id)) }
    func customTrack(_ fileName: String) -> UIImage? { load(trackCoverURL(fileName)) }

    /// Pochettes choisies présentes (noms de fichiers), lues une fois : plus de lecture ratée du disque pour chaque
    /// morceau affiché qui n'en a pas (presque tous).
    private var customNames: Set<String>?
    private var customFiles: Set<String> {
        if let c = customNames { return c }
        let names = Set(((try? FileManager.default.contentsOfDirectory(atPath: customFolder.path)) ?? []))
        customNames = names
        return names
    }
    func hasCustomTrack(_ fileName: String) -> Bool { customFiles.contains(trackCoverURL(fileName).lastPathComponent) }
    func hasCustomPlaylist(_ id: String) -> Bool { customFiles.contains(playlistCoverURL(id).lastPathComponent) }

    /// Pochette choisie, décodée hors du fil principal.
    func custom(_ u: URL, maxPixel: Int) async -> UIImage? {
        guard customFiles.contains(u.lastPathComponent) else { return nil }
        let k = "file:" + u.lastPathComponent + "#\(version)@\(maxPixel)"
        if let m = memory.object(forKey: k as NSString) { return m }
        guard let img = await Self.decodeFile(u, maxPixel: maxPixel) else { return nil }
        remember(img, k)
        return img
    }

    func setPlaylistCover(_ id: String, _ image: UIImage?) {
        save(image, to: playlistCoverURL(id))
        app.playlists.touchCover(id)
    }

    func setTrackCover(_ fileName: String, _ image: UIImage?) { save(image, to: trackCoverURL(fileName)) }

    private func load(_ u: URL) -> UIImage? {
        guard customFiles.contains(u.lastPathComponent) else { return nil }
        let k = "file:" + u.lastPathComponent + "#\(version)"
        if let m = memory.object(forKey: k as NSString) { return m }
        guard let d = try? Data(contentsOf: u), let img = UIImage(data: d) else { return nil }
        remember(img, k)
        return img
    }

    private func save(_ image: UIImage?, to u: URL) {
        if let image {
            let side = min(image.size.width, image.size.height, 1000)
            let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = true
            let r = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: f)
            let sq = r.image { _ in
                let s = max(side / image.size.width, side / image.size.height)
                image.draw(in: CGRect(x: (side - image.size.width * s) / 2, y: (side - image.size.height * s) / 2,
                                      width: image.size.width * s, height: image.size.height * s))
            }
            try? sq.jpegData(compressionQuality: 0.88)?.write(to: u, options: .atomic)
        } else {
            try? FileManager.default.removeItem(at: u)
        }
        version += 1
        customNames = nil
        palettes.removeAll()
        // Les vues se redessinent
        app.coversVersion += 1
    }

    var cacheSize: Int64 {
        let items = (try? FileManager.default.contentsOfDirectory(at: cacheFolder, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return items.reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    }

    func clearCache() {
        memory.removeAllObjects()
        withoutEmbedded.removeAll()
        try? FileManager.default.removeItem(at: cacheFolder)
        try? FileManager.default.createDirectory(at: cacheFolder, withIntermediateDirectories: true)
    }
}

/// Une pochette carrée qui se charge toute seule.
struct CoverView: View {
    @Environment(AppModel.self) private var app
    var song: Song? = nil
    var local: LocalTrack? = nil
    var url: String? = nil
    var playlistID: String? = nil
    var size: CGFloat = 48
    var corner: CGFloat = 6
    var symbol = "music.note"
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: corner).fill(Color.accentColor.opacity(0.15))
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: symbol).font(.system(size: size * 0.38)).foregroundStyle(Color.accentColor)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: corner))
        .task(id: taskKey) { await load() }
    }

    private var taskKey: String { [song?.id, local?.fileName, url, playlistID, String(app.coversVersion)].compactMap { $0 }.joined(separator: "|") }

    /// Pixels utiles à cette taille (écran 3x), par paliers pour partager le cache entre listes.
    private var pixels: Int { size <= 64 ? 192 : size <= 130 ? 400 : Covers.large }

    private func load() async {
        let px = pixels
        if let playlistID {
            var img = await app.covers.custom(app.covers.playlistCoverURL(playlistID), maxPixel: px)
            if img == nil { img = await app.playlistMosaic(playlistID, maxPixel: px) }
            show(img)
        } else if let local { show(await app.covers.image(for: local.song, local: local, maxPixel: px)) }
        else if let song { show(await app.covers.image(for: song, local: app.library.track(for: song), maxPixel: px)) }
        else { show(await app.covers.image(url: url, maxPixel: px)) }
    }

    /// Ligne réutilisée pour un autre morceau pendant l'attente : la pochette de l'ancien n'y est pas posée.
    private func show(_ img: UIImage?) {
        guard !Task.isCancelled else { return }
        image = img
    }
}
