import Foundation

public enum RecapPeriod: String, CaseIterable, Sendable { case WEEK, MONTH, YEAR, ALL }

public struct RecapItem: Hashable, Sendable {
    public var title: String
    public var subtitle: String
    public var count: Int
    public var local: LocalTrack?
    public var thumbnailUrl: String?
    public var minutes: Int = 0
}

/// Récap d'écoute d'une période (même calcul que MeloDyx Android, `data/Recap.kt`).
public struct Recap: Sendable {
    public var period: RecapPeriod
    public var listens: Int
    public var minutes: Int
    public var activeDays: Int
    public var uniqueTracks: Int
    public var uniqueArtists: Int
    public var topArtists: [RecapItem]
    public var topTracks: [RecapItem]
    public var topAlbums: [RecapItem]
    public var hours: [Int]
    /// Lundi d'abord.
    public var weekdays: [Int]
    public var months: [Int]
    public var monthLabels: [String]
    public var longestStreak: Int
    public var bestDay: (at: Millis, count: Int)?
    public var newArtists: [String]
    public var decades: [(decade: Int, count: Int)]
    public var localPercent: Int
    public var estimated: Bool
    public var datedSince: Millis?
    public var dailyMinutes: [Int]
    public var dailyLabels: [String]
    public var previousMinutes: Int?
}

public enum RecapCalculator {

    static let maxSecondsPerListen = 20 * 60
    static let defaultSeconds = 3 * 60
    static let duplicateGapMs: Millis = 10_000

    struct Event {
        var at: Millis; var id: String; var title: String; var artist: String; var dur: Int; var thumb: String?; var exact: Bool
    }

    static var cal: Calendar { var c = Calendar(identifier: .gregorian); c.locale = Locale.current; c.firstWeekday = 2; return c }

    static func date(_ ms: Millis) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
    static func ms(_ d: Date) -> Millis { Millis(d.timeIntervalSince1970 * 1000) }

    public static func startOf(_ period: RecapPeriod, now: Millis = nowMillis()) -> Millis {
        if period == .ALL { return 0 }
        let c = cal
        let today = c.startOfDay(for: date(now))
        switch period {
        case .WEEK: return ms(c.date(byAdding: .day, value: -6, to: today)!)
        case .MONTH: return ms(c.date(from: c.dateComponents([.year, .month], from: today))!)
        case .YEAR: return ms(c.date(from: c.dateComponents([.year], from: today))!)
        case .ALL: return 0
        }
    }

    static func previousStart(_ period: RecapPeriod, from: Millis) -> Millis? {
        let c = cal
        switch period {
        case .WEEK: return ms(c.date(byAdding: .day, value: -7, to: date(from))!)
        case .MONTH: return ms(c.date(byAdding: .month, value: -1, to: date(from))!)
        case .YEAR: return ms(c.date(byAdding: .year, value: -1, to: date(from))!)
        case .ALL: return nil
        }
    }

    public static func compute(_ period: RecapPeriod, log: [Listen], stats: [PlayStat], library: [LocalTrack],
                               now: Millis = nowMillis()) -> Recap {
        let from = startOf(period, now: now)
        let c = cal

        var clean: [Listen] = []
        var lastAt: [String: Millis] = [:]
        for l in log.sorted(by: { $0.at < $1.at }) {
            if let p = lastAt[l.id], l.at - p <= duplicateGapMs { lastAt[l.id] = l.at; continue }
            clean.append(l); lastAt[l.id] = l.at
        }
        let rawByID = Dictionary(grouping: log, by: \.id)
        let thumbs = Dictionary(stats.map { ($0.entry.id, $0.entry.thumbnailUrl) }, uniquingKeysWith: { a, _ in a })

        var events = clean.map { Event(at: $0.at, id: $0.id, title: $0.title, artist: $0.artist, dur: $0.durationSec, thumb: thumbs[$0.id] ?? nil, exact: true) }
        var estimatedAny = false
        for s in stats {
            let logged = rawByID[s.entry.id] ?? []
            let old = s.count - logged.count
            guard old > 0, s.firstPlayed > 0 else { continue }
            let end = max(s.firstPlayed, (logged.map(\.at).min().map { $0 - 1 }) ?? s.lastPlayed)
            for k in 0..<old {
                let at = old == 1 ? s.firstPlayed : s.firstPlayed + (end - s.firstPlayed) * Millis(k) / Millis(old - 1)
                let exact = k == 0 || (k == old - 1 && logged.isEmpty)
                if !exact && at >= from { estimatedAny = true }
                events.append(Event(at: at, id: s.entry.id, title: s.entry.title, artist: s.entry.artist, dur: s.entry.durationSec,
                                    thumb: s.entry.thumbnailUrl, exact: exact))
            }
        }
        let inPeriod = events.filter { $0.at >= from && $0.at <= now }

        var byID: [String: LocalTrack] = [:]
        var byKey: [String: LocalTrack] = [:]
        for t in library {
            if byID[t.id] == nil { byID[t.id] = t }
            let k = key(t.title, t.artist)
            if byKey[k] == nil { byKey[k] = t }
        }
        func localOf(_ e: Event) -> LocalTrack? { byID[e.id] ?? byKey[key(e.title, e.artist)] }
        func seconds(_ e: Event, _ l: LocalTrack?) -> Int {
            let s = e.dur > 0 ? e.dur : (l?.durationSec ?? 0)
            return min(s > 0 ? s : defaultSeconds, maxSecondsPerListen)
        }

        var total = 0, localListens = 0
        var trackCounts: [String: (Event, Int)] = [:]
        var trackOrder: [String] = []
        var trackSeconds: [String: Int] = [:]
        var artists: [String: (String, Int)] = [:]
        var artistSeconds: [String: Int] = [:]
        var albums: [String: (String, LocalTrack, Int)] = [:]
        var decades: [Int: Int] = [:]
        for e in inPeriod {
            let l = localOf(e)
            let s = seconds(e, l)
            total += s
            if l != nil { localListens += 1 }
            if trackCounts[e.id] == nil { trackOrder.append(e.id) }
            trackCounts[e.id] = (e, (trackCounts[e.id]?.1 ?? 0) + 1)
            trackSeconds[e.id, default: 0] += s
            let a = TextTools.mainArtist(l?.artist ?? e.artist)
            if !a.isEmpty {
                let k = TextTools.norm(a)
                artists[k] = (artists[k]?.0 ?? a, (artists[k]?.1 ?? 0) + 1)
                artistSeconds[k, default: 0] += s
            }
            if let l, !l.album.isEmpty {
                let k = l.album.lowercased()
                let cur = albums[k]
                albums[k] = (l.album, cur?.1 ?? l, (cur?.2 ?? 0) + 1)
            }
            if let l, l.year > 0 { decades[l.year / 10 * 10, default: 0] += 1 }
        }

        var dayCounts: [Int: Int] = [:]
        var dayStart: [Int: Millis] = [:]
        var hours = [Int](repeating: 0, count: 24)
        var weekdays = [Int](repeating: 0, count: 7)
        for e in inPeriod where e.exact {
            let d = date(e.at)
            let comps = c.dateComponents([.year, .hour, .weekday], from: d)
            let day = comps.year! * 1000 + c.ordinality(of: .day, in: .year, for: d)!
            dayCounts[day, default: 0] += 1
            if dayStart[day] == nil { dayStart[day] = e.at }
            hours[comps.hour!] += 1
            weekdays[(comps.weekday! + 5) % 7] += 1
        }
        let longest = longestStreak(dayStart.values.sorted())
        let best = dayCounts.max { $0.value < $1.value }.map { (dayStart[$0.key]!, $0.value) }

        let thisMonth = c.date(from: c.dateComponents([.year, .month], from: date(now)))!
        let monthStarts: [Date] = (0..<12).map { i in
            if period == .YEAR {
                let jan = c.date(from: c.dateComponents([.year], from: date(now)))!
                return c.date(byAdding: .month, value: i, to: jan)!
            }
            return c.date(byAdding: .month, value: i - 11, to: thisMonth)!
        }
        var months = [Int](repeating: 0, count: 12)
        for e in events where e.at <= now {
            if let i = monthStarts.lastIndex(where: { ms($0) <= e.at }) { months[i] += 1 }
        }
        let mf = DateFormatter(); mf.dateFormat = "MMM"
        let monthLabels = monthStarts.map { mf.string(from: $0).trimmingCharacters(in: CharacterSet(charactersIn: ".")) }

        var firstByArtist: [String: (String, Millis)] = [:]
        for e in events {
            let a = TextTools.mainArtist(localOf(e)?.artist ?? e.artist)
            guard !a.isEmpty else { continue }
            let k = TextTools.norm(a)
            if let cur = firstByArtist[k], cur.1 <= e.at { continue }
            firstByArtist[k] = (a, e.at)
        }

        var dailyStarts: [Millis] = []
        if period == .WEEK {
            dailyStarts = (0..<7).map { ms(c.date(byAdding: .day, value: $0, to: date(from))!) }
        } else if period == .MONTH {
            let today = c.component(.day, from: date(now))
            dailyStarts = (0..<today).map { ms(c.date(byAdding: .day, value: $0, to: date(from))!) }
        }
        var dailySeconds = [Int](repeating: 0, count: dailyStarts.count)
        if !dailyStarts.isEmpty {
            for e in inPeriod where e.exact {
                if let i = dailyStarts.lastIndex(where: { $0 <= e.at }) { dailySeconds[i] += seconds(e, localOf(e)) }
            }
        }
        let df = DateFormatter(); df.dateFormat = period == .WEEK ? "EEE" : "d"
        let dailyLabels = dailyStarts.map { df.string(from: date($0)).trimmingCharacters(in: CharacterSet(charactersIn: ".")) }

        var previousMinutes: Int?
        if let prevFrom = previousStart(period, from: from), let oldest = events.map(\.at).min(), oldest < from {
            let prevTo = min(prevFrom + (now - from), from)
            previousMinutes = events.filter { $0.at >= prevFrom && $0.at < prevTo }.reduce(0) { $0 + seconds($1, localOf($1)) } / 60
        }

        let newArtists = period == .ALL ? [] : firstByArtist.filter { $0.value.1 >= from && artists[$0.key] != nil }
            .sorted { (artists[$0.key]?.1 ?? 0) > (artists[$1.key]?.1 ?? 0) }.map(\.value.0)

        return Recap(
            period: period, listens: inPeriod.count, minutes: total / 60, activeDays: dayCounts.count,
            uniqueTracks: trackCounts.count, uniqueArtists: artists.count,
            topArtists: artists.sorted { $0.value.1 > $1.value.1 }.prefix(10).map {
                RecapItem(title: $0.value.0, subtitle: "", count: $0.value.1, minutes: (artistSeconds[$0.key] ?? 0) / 60)
            },
            topTracks: trackOrder.compactMap { trackCounts[$0] }.sorted { $0.1 > $1.1 }.prefix(20).map { (e, n) in
                let l = localOf(e)
                return RecapItem(title: l?.title ?? e.title, subtitle: l?.artist ?? e.artist, count: n, local: l,
                                 thumbnailUrl: e.thumb ?? l?.thumbnailUrl, minutes: (trackSeconds[e.id] ?? 0) / 60)
            },
            topAlbums: albums.values.sorted { $0.2 > $1.2 }.prefix(10).map {
                RecapItem(title: $0.0, subtitle: $0.1.artist, count: $0.2, local: $0.1, thumbnailUrl: $0.1.thumbnailUrl)
            },
            hours: hours, weekdays: weekdays, months: months, monthLabels: monthLabels, longestStreak: longest,
            bestDay: best, newArtists: newArtists,
            decades: decades.sorted { $0.value > $1.value }.map { ($0.key, $0.value) },
            localPercent: inPeriod.isEmpty ? 0 : localListens * 100 / inPeriod.count,
            estimated: estimatedAny, datedSince: clean.map(\.at).min(),
            dailyMinutes: dailySeconds.map { $0 / 60 }, dailyLabels: dailyLabels, previousMinutes: previousMinutes)
    }

    static func longestStreak(_ days: [Millis]) -> Int {
        guard !days.isEmpty else { return 0 }
        let c = cal
        let numbers = Array(Set(days.map { c.dateComponents([.day], from: Date(timeIntervalSince1970: 0),
                                                              to: c.startOfDay(for: date($0))).day! })).sorted()
        var best = 1, run = 1
        for i in 1..<max(1, numbers.count) {
            run = numbers[i] == numbers[i - 1] + 1 ? run + 1 : 1
            best = max(best, run)
        }
        return best
    }

    static func key(_ title: String, _ artist: String) -> String {
        TextTools.norm(title) + "|" + TextTools.norm(TextTools.mainArtist(artist))
    }
}

/// Playlists intelligentes et automatiques, calculées à partir de la bibliothèque (rien n'est stocké).
public enum SmartPlaylists {
    public static let autoRecent = "auto:recent"
    public static let autoTop = "auto:top"
    public static let autoAdded = "auto:added"
    public static let autoSize = 25

    public static func evaluate(_ r: SmartRules, tracks: [LocalTrack], stat: (LocalTrack) -> PlayStat?,
                                isFavorite: (LocalTrack) -> Bool, now: Millis = nowMillis()) -> [LocalTrack] {
        let day: Millis = 86_400_000
        let artist = TextTools.norm(r.artist), album = TextTools.norm(r.album), title = TextTools.norm(r.title)
        let matching = tracks.filter { t in
            (artist.isEmpty || TextTools.norm(t.artist).contains(artist)) &&
                (album.isEmpty || TextTools.norm(t.album).contains(album)) &&
                (title.isEmpty || TextTools.norm(t.title).contains(title)) &&
                (!r.favoritesOnly || isFavorite(t)) &&
                (r.format == nil || t.format?.rawValue == r.format) &&
                (r.yearFrom <= 0 || (t.year > 0 && t.year >= r.yearFrom)) &&
                (r.yearTo <= 0 || (t.year > 0 && t.year <= r.yearTo)) &&
                (r.addedWithinDays <= 0 || now - t.addedAt <= Millis(r.addedWithinDays) * day) &&
                (r.minPlays <= 0 || (stat(t)?.count ?? 0) >= r.minPlays) &&
                (r.notPlayedForDays <= 0 || stat(t).map { now - $0.lastPlayed >= Millis(r.notPlayedForDays) * day } ?? true)
        }
        let sorted: [LocalTrack]
        switch r.sort {
        case .ADDED: sorted = matching.sorted { $0.addedAt > $1.addedAt }
        case .MOST_PLAYED: sorted = matching.sorted {
            let a = stat($0), b = stat($1)
            return (a?.count ?? 0) != (b?.count ?? 0) ? (a?.count ?? 0) > (b?.count ?? 0) : (a?.lastPlayed ?? 0) > (b?.lastPlayed ?? 0)
        }
        case .RECENTLY_PLAYED: sorted = matching.sorted { (stat($0)?.lastPlayed ?? 0) > (stat($1)?.lastPlayed ?? 0) }
        case .TITLE: sorted = matching.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        case .ARTIST: sorted = matching.sorted {
            ($0.artist.lowercased(), $0.album.lowercased(), $0.discNumber, $0.trackNumber)
                < ($1.artist.lowercased(), $1.album.lowercased(), $1.discNumber, $1.trackNumber)
        }
        case .YEAR: sorted = matching.sorted {
            ($0.year > 0 ? $0.year : .max, $0.artist.lowercased(), $0.album.lowercased(), $0.trackNumber)
                < ($1.year > 0 ? $1.year : .max, $1.artist.lowercased(), $1.album.lowercased(), $1.trackNumber)
        }
        }
        return r.limit > 0 ? Array(sorted.prefix(r.limit)) : sorted
    }
}
