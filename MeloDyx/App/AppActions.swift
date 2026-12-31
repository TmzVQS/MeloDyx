import CoreTransferable
import Foundation
import MeloKit
import UIKit

/// Les feuilles (sheets) qu'on peut ouvrir de partout.
enum AppSheet: Identifiable {
    case addToPlaylist([Song])
    case editTrack(LocalTrack)
    case importLink
    case newPlaylist([Song])
    case smartEditor(LocalPlaylist?)
    case scan(ScanPurpose)
    case pairingCode

    var id: String {
        switch self {
        case .addToPlaylist(let s): "add" + s.map(\.id).joined()
        case .editTrack(let t): "edit" + t.id
        case .importLink: "import"
        case .newPlaylist: "new"
        case .smartEditor(let p): "smart" + (p?.id ?? "")
        case .scan(let p): "scan\(p)"
        case .pairingCode: "pairing"
        }
    }
}

enum ScanPurpose: Hashable { case device, domotech }

extension AppModel {

    /// Ouvre un élément d'une page en ligne.
    func openItem(_ item: OnlineItem) {
        switch item.kind {
        case .song, .video:
            if let s = item.song { player.play([s]) }
        case .album: route = .album(item.id)
        case .artist: route = .artist(item.id)
        case .playlist:
            route = .playlist(item.id.hasPrefix("VL") ? String(item.id.dropFirst(2)) : item.id)
        case .mood:
            route = .online(item.id + "|" + (item.params ?? ""), title: item.title)
        }
    }

    /// Radio d'un morceau : le morceau, puis des titres dans le même esprit.
    func startRadio(_ song: Song) {
        Task {
            guard let id = song.youtubeID, let r = try? await InnerTube.shared.next(videoId: id) else { player.play([song]); return }
            var list = [song]
            list += r.songs.filter { $0.id != song.id }
            player.play(list)
        }
    }

    /// Joue une collection de morceaux de la bibliothèque.
    func play(_ tracks: [LocalTrack], startAt: Int? = nil, shuffled: Bool = false) {
        player.play(tracks.map(\.song), startAt: startAt, shuffled: shuffled)
    }

    /// Partage d'une ligne de paroles en image.
    func lyricImage(line: String, song: Song) async -> UIImage {
        let cover = await covers.image(for: song, local: library.track(for: song))
        let size = CGSize(width: 1080, height: 1080)
        let format = UIGraphicsImageRendererFormat(); format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor(red: 0.84, green: 0.19, blue: 0.31, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            if let cover {
                cover.draw(in: CGRect(x: 80, y: 80, width: 200, height: 200))
            }
            let para = NSMutableParagraphStyle(); para.lineBreakMode = .byWordWrapping
            (line as NSString).draw(in: CGRect(x: 80, y: 340, width: 920, height: 560), withAttributes: [
                .font: UIFont.systemFont(ofSize: 72, weight: .bold), .foregroundColor: UIColor.white, .paragraphStyle: para])
            let who = "\(song.title) — \(song.artist)" as NSString
            who.draw(at: CGPoint(x: 300, y: 160), withAttributes: [.font: UIFont.systemFont(ofSize: 36, weight: .semibold),
                                                                     .foregroundColor: UIColor.white.withAlphaComponent(0.9)])
            ("MéloDyx" as NSString).draw(at: CGPoint(x: 80, y: 960), withAttributes: [.font: UIFont.systemFont(ofSize: 30, weight: .medium),
                                                                                    .foregroundColor: UIColor.white.withAlphaComponent(0.7)])
        }
    }

    /// Playlist au format M3U (lisible par d'autres lecteurs).
    func m3u(_ p: LocalPlaylist) -> String {
        var out = "#EXTM3U\n#PLAYLIST:\(p.name)\n"
        for e in songs(of: p) {
            out += "#EXTINF:\(e.durationSec),\(e.artist) - \(e.title)\n"
            if let t = library.track(for: e) { out += "MeloDyx/\(t.fileName)\n" }
            else if let id = e.youtubeID { out += "https://music.youtube.com/watch?v=\(id)\n" }
        }
        return out
    }
}

/// La playlist en M3U, écrite seulement au moment du partage (et plus à chaque affichage de la page).
struct M3UExport: Transferable {
    let text: @MainActor @Sendable () -> String
    static var transferRepresentation: some TransferRepresentation { ProxyRepresentation { (e: M3UExport) in await e.text() } }
}
