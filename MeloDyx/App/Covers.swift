import AVFoundation
import CryptoKit
import Foundation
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
        memory.countLimit = 400
    }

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

    func image(url: String?) async -> UIImage? {
        guard let url, let u = URL(string: url) else { return nil }
        let k = Self.key(url)
        if let m = memory.object(forKey: k as NSString) { return m }
        let file = cacheFolder.appendingPathComponent(k)
        if let d = try? Data(contentsOf: file), let img = UIImage(data: d) {
            memory.setObject(img, forKey: k as NSString); return img
        }
        guard let (d, resp) = try? await URLSession.shared.data(from: u), (resp as? HTTPURLResponse)?.statusCode == 200,
              let img = UIImage(data: d) else { return nil }
        try? d.write(to: file)
        memory.setObject(img, forKey: k as NSString)
        return img
    }

    // MARK: - Morceaux

    /// Pochette d'un morceau : choisie par l'utilisateur, intégrée au fichier, ou en ligne.
    func image(for song: Song, local: LocalTrack?) async -> UIImage? {
        if let local {
            if let c = customTrack(local.fileName) { return c }
            if let e = await embedded(local) { return e }
            if let u = local.thumbnailUrl { return await image(url: u) }
        }
        return await image(url: song.thumbnailUrl)
    }

    func embedded(_ t: LocalTrack) async -> UIImage? {
        let k = "emb:" + t.fileName
        if let m = memory.object(forKey: k as NSString) { return m }
        let asset = AVURLAsset(url: app.library.url(of: t))
        guard let md = try? await asset.load(.commonMetadata) else { return nil }
        for m in md where m.commonKey == .commonKeyArtwork {
            if let d = try? await m.load(.dataValue), let img = UIImage(data: d) {
                let small = img.preparingThumbnail(of: CGSize(width: 600, height: 600)) ?? img
                memory.setObject(small, forKey: k as NSString)
                return small
            }
        }
        return nil
    }

    /// Pochette carrée (JPEG) à intégrer au fichier : une vignette de vidéo 16:9 est recadrée au centre.
    func squareArtwork(from url: String?) async -> Data? {
        guard let img = await image(url: url) else { return nil }
        let side = min(img.size.width, img.size.height)
        let rect = CGRect(x: (img.size.width - side) / 2, y: (img.size.height - side) / 2, width: side, height: side)
        let r = UIGraphicsImageRenderer(size: CGSize(width: min(side, 800), height: min(side, 800)))
        let out = r.image { _ in img.draw(in: CGRect(x: -rect.minX * min(side, 800) / side, y: -rect.minY * min(side, 800) / side,
                                                   width: img.size.width * min(side, 800) / side, height: img.size.height * min(side, 800) / side)) }
        return out.jpegData(compressionQuality: 0.88)
    }

    // MARK: - Pochettes choisies

    func playlistCoverURL(_ id: String) -> URL { customFolder.appendingPathComponent("playlist-\(Self.key(id)).jpg") }
    func trackCoverURL(_ fileName: String) -> URL { customFolder.appendingPathComponent("morceau-\(Self.key(fileName)).jpg") }

    func customPlaylist(_ id: String) -> UIImage? { load(playlistCoverURL(id)) }
    func customTrack(_ fileName: String) -> UIImage? { load(trackCoverURL(fileName)) }

    func setPlaylistCover(_ id: String, _ image: UIImage?) {
        save(image, to: playlistCoverURL(id))
        app.playlists.touchCover(id)
    }

    func setTrackCover(_ fileName: String, _ image: UIImage?) { save(image, to: trackCoverURL(fileName)) }

    private func load(_ u: URL) -> UIImage? {
        let k = "file:" + u.lastPathComponent + "#\(version)"
        if let m = memory.object(forKey: k as NSString) { return m }
        guard let d = try? Data(contentsOf: u), let img = UIImage(data: d) else { return nil }
        memory.setObject(img, forKey: k as NSString)
        return img
    }

    private func save(_ image: UIImage?, to u: URL) {
        if let image {
            let side = min(image.size.width, image.size.height, 1000)
            let r = UIGraphicsImageRenderer(size: CGSize(width: side, height: side))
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
        // Les vues se redessinent
        app.coversVersion += 1
    }

    var cacheSize: Int64 {
        let items = (try? FileManager.default.contentsOfDirectory(at: cacheFolder, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return items.reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    }

    func clearCache() {
        memory.removeAllObjects()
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

    private func load() async {
        if let playlistID {
            if let c = app.covers.customPlaylist(playlistID) { image = c; return }
            image = await app.playlistMosaic(playlistID)
            return
        }
        if let local { image = await app.covers.image(for: local.song, local: local); return }
        if let song {
            image = await app.covers.image(for: song, local: app.library.track(song.id))
            return
        }
        image = await app.covers.image(url: url)
    }
}
