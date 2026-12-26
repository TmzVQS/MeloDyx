import Foundation

/// Lecture des réponses de YouTube Music (InnerTube). Tout est défensif : un champ qui manque
/// donne un élément incomplet ou ignoré, jamais une erreur.
public enum YTParse {

    // MARK: - Éléments

    /// Une ligne de liste (résultat de recherche, titre d'album, de playlist…).
    public static func responsiveItem(_ r: JSON, fallbackArtist: String? = nil, fallbackArtistId: String? = nil,
                                      fallbackThumb: String? = nil, album: (String, String?)? = nil) -> OnlineItem? {
        let cols = r["flexColumns"].array.map { $0["musicResponsiveListItemFlexColumnRenderer"]["text"] }
        guard let titleCol = cols.first, let title = titleCol.text, !title.isEmpty else { return nil }
        let thumb = bestThumbnail(r["thumbnail"]) ?? fallbackThumb
        let subtitleRuns = cols.count > 1 ? cols[1].runs : []
        let fixed = r["fixedColumns"].array.compactMap { $0["musicResponsiveListItemFixedColumnRenderer"]["text"].text }

        let videoId = r.at("playlistItemData.videoId").string
            ?? titleCol.runs.first?.at("navigationEndpoint.watchEndpoint.videoId").string
            ?? r.find("playNavigationEndpoint")?.at("watchEndpoint.videoId").string

        if let videoId {
            let meta = runsMeta(subtitleRuns)
            var artist = meta.artists.map(\.0).joined(separator: ", ")
            var artistId = meta.artists.first?.1
            if artist.isEmpty { artist = fallbackArtist ?? "" ; artistId = artistId ?? fallbackArtistId }
            let duration = fixed.compactMap(parseDuration).first ?? meta.duration ?? 0
            let type = titleCol.runs.first?.at("navigationEndpoint.watchEndpoint.watchEndpointMusicSupportedConfigs.watchEndpointMusicConfig.musicVideoType").string
                ?? r.find("musicVideoType")?.string
            let isVideo = type == "MUSIC_VIDEO_TYPE_UGC" || type == "MUSIC_VIDEO_TYPE_OMV" && meta.album == nil && album == nil
            let song = Song(id: videoId, title: title, artist: cleanArtist(artist), durationSec: duration,
                            thumbnailUrl: thumb, album: meta.album?.0 ?? album?.0, albumId: meta.album?.1 ?? album?.1,
                            artistId: artistId)
            return OnlineItem(kind: isVideo ? .video : .song, id: videoId, title: title,
                              subtitle: subtitleText(subtitleRuns), thumbnailUrl: thumb, song: song)
        }

        guard let browse = r["navigationEndpoint"]["browseEndpoint"].dict.map(JSON.init) else { return nil }
        guard let browseId = browse["browseId"].string else { return nil }
        let kind = kindOf(pageType: browse.at("browseEndpointContextSupportedConfigs.browseEndpointContextMusicConfig.pageType").string, browseId: browseId)
        return OnlineItem(kind: kind, id: browseId, title: title, subtitle: subtitleText(subtitleRuns),
                          thumbnailUrl: thumb, playlistId: r.find("watchPlaylistEndpoint")?["playlistId"].string,
                          year: yearIn(subtitleText(subtitleRuns)))
    }

    /// Une carte (carrousel de l'accueil, albums d'un artiste…).
    public static func twoRowItem(_ r: JSON) -> OnlineItem? {
        guard let title = r["title"].text else { return nil }
        let subtitleRuns = r["subtitle"].runs
        let subtitle = r["subtitle"].text ?? ""
        let thumb = bestThumbnail(r["thumbnailRenderer"])
        let nav = r["navigationEndpoint"]
        if let videoId = nav.at("watchEndpoint.videoId").string {
            let meta = runsMeta(subtitleRuns)
            let type = nav.at("watchEndpoint.watchEndpointMusicSupportedConfigs.watchEndpointMusicConfig.musicVideoType").string
            let song = Song(id: videoId, title: title, artist: cleanArtist(meta.artists.map(\.0).joined(separator: ", ")),
                            durationSec: meta.duration ?? 0, thumbnailUrl: thumb, album: meta.album?.0, albumId: meta.album?.1,
                            artistId: meta.artists.first?.1)
            return OnlineItem(kind: type == "MUSIC_VIDEO_TYPE_ATV" ? .song : .video, id: videoId, title: title,
                              subtitle: subtitle, thumbnailUrl: thumb, song: song)
        }
        if let browseId = nav.at("browseEndpoint.browseId").string {
            let pageType = nav.at("browseEndpoint.browseEndpointContextSupportedConfigs.browseEndpointContextMusicConfig.pageType").string
            return OnlineItem(kind: kindOf(pageType: pageType, browseId: browseId), id: browseId, title: title,
                              subtitle: subtitle, thumbnailUrl: thumb,
                              playlistId: r.find("watchPlaylistEndpoint")?["playlistId"].string, year: yearIn(subtitle))
        }
        if let playlistId = nav.at("watchPlaylistEndpoint.playlistId").string {
            return OnlineItem(kind: .playlist, id: "VL" + playlistId, title: title, subtitle: subtitle,
                              thumbnailUrl: thumb, playlistId: playlistId)
        }
        return nil
    }

    /// Bouton d'humeur ou de genre.
    public static func navigationButton(_ r: JSON) -> OnlineItem? {
        guard let title = r["buttonText"].text, let id = r.at("clickCommand.browseEndpoint.browseId").string else { return nil }
        return OnlineItem(kind: .mood, id: id, title: title, params: r.at("clickCommand.browseEndpoint.params").string)
    }

    /// Un élément de la file « À suivre » (endpoint next).
    public static func panelVideo(_ r: JSON) -> Song? {
        guard let videoId = r["videoId"].string, let title = r["title"].text else { return nil }
        let meta = runsMeta(r["longBylineText"].runs.isEmpty ? r["shortBylineText"].runs : r["longBylineText"].runs)
        var artist = meta.artists.map(\.0).joined(separator: ", ")
        if artist.isEmpty { artist = r["shortBylineText"].text ?? "" }
        return Song(id: videoId, title: title, artist: cleanArtist(artist),
                    durationSec: r["lengthText"].text.flatMap(parseDuration) ?? 0,
                    thumbnailUrl: bestThumbnail(r["thumbnail"]), album: meta.album?.0, albumId: meta.album?.1,
                    artistId: meta.artists.first?.1)
    }

    /// Tout élément connu, quel que soit son type.
    public static func anyItem(_ j: JSON) -> OnlineItem? {
        if let r = j["musicResponsiveListItemRenderer"].dict { return responsiveItem(JSON(r)) }
        if let r = j["musicTwoRowItemRenderer"].dict { return twoRowItem(JSON(r)) }
        if let r = j["musicNavigationButtonRenderer"].dict { return navigationButton(JSON(r)) }
        if let r = j["playlistPanelVideoRenderer"].dict, let s = panelVideo(JSON(r)) {
            return OnlineItem(kind: .song, id: s.id, title: s.title, subtitle: s.artist, thumbnailUrl: s.thumbnailUrl, song: s)
        }
        return nil
    }

    // MARK: - Rangées

    /// Les rangées d'une page (accueil, artiste, humeur, classements…).
    public static func shelves(_ contents: [JSON]) -> [Shelf] {
        contents.compactMap { section -> Shelf? in
            if let c = section["musicCarouselShelfRenderer"].dict.map(JSON.init) {
                let header = c.at("header.musicCarouselShelfBasicHeaderRenderer")
                let more = header.at("moreContentButton.buttonRenderer.navigationEndpoint.browseEndpoint")
                let items = c["contents"].array.compactMap(anyItem)
                guard !items.isEmpty else { return nil }
                return Shelf(title: header["title"].text ?? "", items: items,
                             moreId: more["browseId"].string, moreParams: more["params"].string)
            }
            if let s = section["musicShelfRenderer"].dict.map(JSON.init) {
                let items = s["contents"].array.compactMap(anyItem)
                guard !items.isEmpty else { return nil }
                let more = s.at("bottomEndpoint.browseEndpoint")
                return Shelf(title: s["title"].text ?? "", items: items, moreId: more["browseId"].string,
                             moreParams: more["params"].string)
            }
            if let g = section["gridRenderer"].dict.map(JSON.init) {
                let items = g["items"].array.compactMap(anyItem)
                guard !items.isEmpty else { return nil }
                return Shelf(title: g.at("header.gridHeaderRenderer.title").text ?? "", items: items)
            }
            if let p = section["musicPlaylistShelfRenderer"].dict.map(JSON.init) {
                let items = p["contents"].array.compactMap(anyItem)
                return items.isEmpty ? nil : Shelf(title: "", items: items)
            }
            return nil
        }
    }

    // MARK: - Pages

    public static func search(_ root: JSON) -> SearchPage {
        let sections = root.at("contents.tabbedSearchResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents").array
        var items: [OnlineItem] = []
        var continuation: String?
        for s in sections {
            if let shelf = s["musicShelfRenderer"].dict.map(JSON.init) {
                items += shelf["contents"].array.compactMap(anyItem)
                continuation = continuation ?? shelf.at("continuations.0.nextContinuationData.continuation").string
            } else if let card = s["musicCardShelfRenderer"].dict.map(JSON.init) {
                if let top = topResult(card) { items.append(top) }
                items += card["contents"].array.compactMap(anyItem)
            }
        }
        return SearchPage(items: dedupe(items), continuation: continuation)
    }

    public static func searchContinuation(_ root: JSON) -> SearchPage {
        let shelf = root.at("continuationContents.musicShelfContinuation")
        return SearchPage(items: dedupe(shelf["contents"].array.compactMap(anyItem)),
                          continuation: shelf.at("continuations.0.nextContinuationData.continuation").string)
    }

    private static func topResult(_ card: JSON) -> OnlineItem? {
        guard let title = card["title"].text else { return nil }
        let nav = card.at("title.runs.0.navigationEndpoint")
        let thumb = bestThumbnail(card["thumbnail"])
        let subtitleRuns = card["subtitle"].runs
        if let videoId = nav.at("watchEndpoint.videoId").string {
            let meta = runsMeta(subtitleRuns)
            let song = Song(id: videoId, title: title, artist: cleanArtist(meta.artists.map(\.0).joined(separator: ", ")),
                            durationSec: meta.duration ?? 0, thumbnailUrl: thumb, album: meta.album?.0, albumId: meta.album?.1,
                            artistId: meta.artists.first?.1)
            return OnlineItem(kind: .song, id: videoId, title: title, subtitle: card["subtitle"].text ?? "", thumbnailUrl: thumb, song: song)
        }
        if let browseId = nav.at("browseEndpoint.browseId").string {
            let pt = nav.at("browseEndpoint.browseEndpointContextSupportedConfigs.browseEndpointContextMusicConfig.pageType").string
            return OnlineItem(kind: kindOf(pageType: pt, browseId: browseId), id: browseId, title: title,
                              subtitle: card["subtitle"].text ?? "", thumbnailUrl: thumb)
        }
        return nil
    }

    public static func suggestions(_ root: JSON) -> [String] {
        root.findAll("searchSuggestionRenderer").compactMap { $0["suggestion"].text }
    }

    /// Page d'album ou de playlist.
    public static func collection(_ root: JSON) -> OnlinePage {
        var page = OnlinePage()
        let two = root.at("contents.twoColumnBrowseResultsRenderer")
        let header = root.find("musicResponsiveHeaderRenderer")
            ?? root.find("musicDetailHeaderRenderer")
            ?? root.find("musicEditablePlaylistDetailHeaderRenderer")?.find("musicResponsiveHeaderRenderer")
        if let h = header {
            page.title = h["title"].text ?? ""
            page.subtitle = h["subtitle"].text ?? ""
            page.secondSubtitle = h["secondSubtitle"].text ?? ""
            page.thumbnailUrl = bestThumbnail(h["thumbnail"])
            page.description = h.find("description")?.find("description")?.text ?? h["description"].text ?? ""
            page.artistName = h["straplineTextOne"].text
            page.artistId = h["straplineTextOne"].runs.first?.at("navigationEndpoint.browseEndpoint.browseId").string
            page.year = yearIn(page.subtitle)
            page.playlistId = h.find("watchPlaylistEndpoint")?["playlistId"].string
        }
        if page.playlistId == nil {
            page.playlistId = root.at("microformat.microformatDataRenderer.urlCanonical").string
                .flatMap { URLComponents(string: $0)?.queryItems?.first { $0.name == "list" }?.value }
        }
        let isAlbum = page.playlistId?.hasPrefix("OLAK") == true
        let albumArtist = page.artistName
        let shelfContents = two.at("secondaryContents.sectionListRenderer.contents").array
        for s in shelfContents {
            let list = s["musicShelfRenderer"]["contents"].array + s["musicPlaylistShelfRenderer"]["contents"].array
            for row in list {
                guard let r = row["musicResponsiveListItemRenderer"].dict.map(JSON.init) else {
                    if let t = row.find("continuationCommand")?["token"].string { page.continuation = t }
                    continue
                }
                if let it = responsiveItem(r, fallbackArtist: albumArtist, fallbackArtistId: page.artistId,
                                           fallbackThumb: isAlbum ? page.thumbnailUrl : nil,
                                           album: isAlbum ? (page.title, nil) : nil), var song = it.song {
                    if isAlbum, song.thumbnailUrl == nil { song.thumbnailUrl = page.thumbnailUrl }
                    page.songs.append(song)
                }
            }
            if let token = s.find("musicPlaylistShelfRenderer")?.find("continuationCommand")?["token"].string {
                page.continuation = token
            }
        }
        page.shelves = shelves(shelfContents.filter { $0["musicCarouselShelfRenderer"].dict != nil })
        return page
    }

    /// Suite d'une longue playlist.
    public static func collectionContinuation(_ root: JSON) -> ([Song], String?) {
        let items = root.findAll("appendContinuationItemsAction").first?["continuationItems"].array
            ?? root.at("continuationContents.musicPlaylistShelfContinuation.contents").array
        var songs: [Song] = []
        var next: String?
        for row in items {
            if let r = row["musicResponsiveListItemRenderer"].dict.map(JSON.init), let s = responsiveItem(r)?.song {
                songs.append(s)
            } else if let t = row.find("continuationCommand")?["token"].string {
                next = t
            }
        }
        return (songs, next)
    }

    public static func artist(_ root: JSON) -> OnlinePage {
        var page = OnlinePage()
        let header = root["header"]["musicImmersiveHeaderRenderer"].dict.map(JSON.init)
            ?? root["header"]["musicVisualHeaderRenderer"].dict.map(JSON.init)
            ?? root.find("musicResponsiveHeaderRenderer") ?? JSON(nil)
        page.title = header["title"].text ?? ""
        page.description = header["description"].text ?? ""
        page.subtitle = header["monthlyListenerCount"].text ?? ""
        page.thumbnailUrl = bestThumbnail(header["thumbnail"])
        page.radioPlaylistId = header.at("startRadioButton.buttonRenderer.navigationEndpoint.watchEndpoint.playlistId").string
            ?? header.at("startRadioButton.buttonRenderer.navigationEndpoint.watchPlaylistEndpoint.playlistId").string
        let contents = root.at("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents").array
        page.shelves = shelves(contents)
        return page
    }

    /// Accueil, humeurs, classements, page d'une humeur… : titre + rangées.
    public static func browse(_ root: JSON) -> OnlinePage {
        var page = OnlinePage()
        page.title = root.find("musicHeaderRenderer")?["title"].text ?? root.at("header.musicHeaderRenderer.title").text ?? ""
        let contents = root.at("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents").array
        page.shelves = shelves(contents)
        page.continuation = root.at("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.continuations.0.nextContinuationData.continuation").string
        return page
    }

    /// File « À suivre » / radio d'un morceau.
    public static func next(_ root: JSON) -> (songs: [Song], continuation: String?, lyricsId: String?, relatedId: String?) {
        let panel = root.find("playlistPanelRenderer") ?? root.at("continuationContents.playlistPanelContinuation")
        let songs = panel["contents"].array.compactMap { item -> Song? in
            if let r = item["playlistPanelVideoRenderer"].dict { return panelVideo(JSON(r)) }
            if let r = item.find("playlistPanelVideoRenderer") { return panelVideo(r) }
            return nil
        }
        let cont = panel.at("continuations.0.nextRadioContinuationData.continuation").string
            ?? panel.at("continuations.0.nextContinuationData.continuation").string
        let tabs = root.at("contents.singleColumnMusicWatchNextResultsRenderer.tabbedRenderer.watchNextTabbedResultsRenderer.tabs").array
        var lyricsId: String?, relatedId: String?
        for t in tabs {
            guard let id = t.at("tabRenderer.endpoint.browseEndpoint.browseId").string else { continue }
            if id.hasPrefix("MPLY") { lyricsId = id } else if id.hasPrefix("MPTR") { relatedId = id }
        }
        return (songs, cont, lyricsId, relatedId)
    }

    // MARK: - Outils

    /// Artistes (avec identifiant), album, durée à partir d'une ligne « Artiste • Album • 3:21 ».
    static func runsMeta(_ runs: [JSON]) -> (artists: [(String, String?)], album: (String, String?)?, duration: Int?) {
        var artists: [(String, String?)] = []
        var album: (String, String?)?
        var duration: Int?
        var plain: [String] = []
        for r in runs {
            let text = r["text"].string ?? ""
            let browse = r.at("navigationEndpoint.browseEndpoint")
            let pt = browse.at("browseEndpointContextSupportedConfigs.browseEndpointContextMusicConfig.pageType").string
            if let id = browse["browseId"].string {
                if pt == "MUSIC_PAGE_TYPE_ALBUM" || id.hasPrefix("MPRE") { album = (text, id); continue }
                if pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL" || id.hasPrefix("UC") {
                    artists.append((text, id)); continue
                }
            }
            if let d = parseDuration(text) { duration = d; continue }
            plain.append(text)
        }
        if artists.isEmpty {
            // Pas de liens : « Titre • Artiste • 3:21 » ou « Artiste • 1,2 M vues »
            let parts = plain.joined().components(separatedBy: " • ").map { $0.trimmingCharacters(in: .whitespaces) }
            if let name = parts.first(where: { !$0.isEmpty && !isLabel($0) && parseDuration($0) == nil && !isCount($0) }) {
                artists = [(name, nil)]
            }
        }
        return (artists, album, duration)
    }

    private static let labels: Set<String> = ["titre", "vidéo", "video", "song", "album", "single", "ep", "artiste", "artist",
                                              "playlist", "épisode", "episode", "podcast", "profil", "profile"]
    static func isLabel(_ s: String) -> Bool { labels.contains(s.lowercased()) }
    static func isCount(_ s: String) -> Bool {
        let l = s.lowercased()
        return l.hasSuffix("vues") || l.hasSuffix("views") || l.hasSuffix("lectures") || l.hasSuffix("plays")
            || l.hasSuffix("abonnés") || l.hasSuffix("subscribers") || l.contains("auditeurs") || l.hasSuffix("titres")
    }

    static func subtitleText(_ runs: [JSON]) -> String { runs.compactMap { $0["text"].string }.joined() }

    static func kindOf(pageType: String?, browseId: String) -> OnlineItem.Kind {
        switch pageType {
        case "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK": return .album
        case "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL", "MUSIC_PAGE_TYPE_LIBRARY_ARTIST": return .artist
        case "MUSIC_PAGE_TYPE_PLAYLIST": return .playlist
        default:
            if browseId.hasPrefix("MPRE") { return .album }
            if browseId.hasPrefix("UC") { return .artist }
            return .playlist
        }
    }

    /// La plus grande vignette, agrandie quand c'est une image de YouTube Music (=w60-h60 → =w544-h544).
    public static func bestThumbnail(_ j: JSON) -> String? {
        guard let list = j.find("thumbnails")?.array, let last = list.last?["url"].string else { return nil }
        return upscale(last)
    }

    public static func upscale(_ url: String) -> String {
        var u = url.hasPrefix("//") ? "https:" + url : url
        if let r = u.range(of: #"=w\d+-h\d+"#, options: .regularExpression) {
            u.replaceSubrange(r, with: "=w544-h544")
        }
        return u
    }

    static func yearIn(_ s: String) -> Int? {
        guard let r = s.range(of: #"\b(19|20)\d{2}\b"#, options: .regularExpression) else { return nil }
        return Int(s[r])
    }

    /// « Artiste - Topic » / « ArtisteVEVO » → « Artiste ».
    public static func cleanArtist(_ raw: String) -> String {
        var s = raw
        if s.hasSuffix(" - Topic") { s.removeLast(" - Topic".count) }
        if s.hasSuffix("VEVO") { s.removeLast(4) }
        return s.trimmingCharacters(in: .whitespaces)
    }

    static func dedupe(_ items: [OnlineItem]) -> [OnlineItem] {
        var seen = Set<String>()
        return items.filter { seen.insert($0.id).inserted }
    }
}
