import Charts
import MeloKit
import SwiftUI

/// Ton récap : écoutes, temps, jours, série record, artistes, titres et albums préférés, découvertes,
/// décennies, mois par mois, jours de la semaine et heures.
struct RecapView: View {
    @Environment(AppModel.self) private var app
    @State private var period: RecapPeriod = .MONTH
    @State private var recap: Recap?
    @Environment(\.horizontalSizeClass) private var hSize

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                Picker("Période", selection: $period) {
                    Text("7 jours").tag(RecapPeriod.WEEK); Text("Ce mois-ci").tag(RecapPeriod.MONTH)
                    Text("Cette année").tag(RecapPeriod.YEAR); Text("Toujours").tag(RecapPeriod.ALL)
                }
                .pickerStyle(.segmented)
                if let r = recap {
                    if r.listens == 0 {
                        Placeholder(icon: "chart.bar", title: "Pas encore d'écoute sur cette période")
                    } else {
                        content(r)
                    }
                } else { ProgressView().frame(maxWidth: .infinity) }
            }
            .padding()
            .frame(maxWidth: 900).frame(maxWidth: .infinity)
        }
        .navigationTitle("Ton récap")
        #if DEBUG
        .defaultScrollAnchor(CommandLine.arguments.contains("-meloBas") ? .bottom : .top)
        #endif
        .task(id: period) {
            let log = app.history.listens, stats = Array(app.history.stats.values), lib = app.library.displayTracks, p = period
            let r = await Task.detached { RecapCalculator.compute(p, log: log, stats: stats, library: lib) }.value
            // Une autre période choisie entre-temps
            if !Task.isCancelled { recap = r }
        }
    }

    @ViewBuilder private func content(_ r: Recap) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: hSize == .regular ? 3 : 2), spacing: 12) {
            tile("\(r.minutes.listenTime)", "temps d'écoute", compare(r))
            tile("\(r.listens)", "écoutes")
            tile("\(r.activeDays)", "jours d'écoute")
            tile("\(r.longestStreak) j", "série record")
            tile("\(r.uniqueTracks)", "titres différents")
            tile("\(r.uniqueArtists)", "artistes")
        }
        if r.estimated { Text("Une partie des anciennes écoutes est estimée.").font(.caption).foregroundStyle(.secondary) }
        if !r.dailyMinutes.isEmpty {
            section("Minutes par jour") {
                Chart(Array(zip(r.dailyLabels, r.dailyMinutes).enumerated()), id: \.offset) { _, v in
                    BarMark(x: .value("Jour", v.0), y: .value("Minutes", v.1)).foregroundStyle(Color.accentColor)
                }
                .frame(height: 160)
            }
        }
        ranked("Artistes préférés", r.topArtists)
        ranked("Titres préférés", r.topTracks)
        if !r.topAlbums.isEmpty { ranked("Albums préférés", r.topAlbums) }
        if !r.newArtists.isEmpty {
            section("Découvertes") { Text(r.newArtists.prefix(15).joined(separator: ", ")) }
        }
        section("Mois par mois") {
            Chart(Array(zip(r.monthLabels, r.months).enumerated()), id: \.offset) { _, v in
                BarMark(x: .value("Mois", v.0), y: .value("Écoutes", v.1)).foregroundStyle(Color.accentColor.gradient)
            }
            .frame(height: 160)
        }
        section("Jours de la semaine") {
            let days = ["lun", "mar", "mer", "jeu", "ven", "sam", "dim"]
            Chart(Array(zip(days, r.weekdays).enumerated()), id: \.offset) { _, v in
                BarMark(x: .value("Jour", v.0), y: .value("Écoutes", v.1)).foregroundStyle(Color.accentColor)
            }
            .frame(height: 140)
        }
        section("Heures d'écoute") {
            Chart(Array(r.hours.enumerated()), id: \.offset) { h, n in
                BarMark(x: .value("Heure", h), y: .value("Écoutes", n)).foregroundStyle(Color.accentColor)
            }
            .frame(height: 140)
        }
        if !r.decades.isEmpty {
            section("Décennies") {
                ForEach(r.decades.prefix(6), id: \.decade) { d in LabeledContent("Années " + String(d.decade), value: "\(d.count) écoutes") }
            }
        }
        if let b = r.bestDay {
            Text("Ton plus grand jour : \(Date(timeIntervalSince1970: Double(b.at) / 1000).formatted(date: .long, time: .omitted)), \(b.count) écoutes.")
                .font(.callout).foregroundStyle(.secondary)
        }
    }

    private func compare(_ r: Recap) -> String? {
        guard let p = r.previousMinutes, p > 0 else { return nil }
        let d = (r.minutes - p) * 100 / p
        return d >= 0 ? "+\(d) % vs avant" : "\(d) % vs avant"
    }

    private func tile(_ value: String, _ label: String, _ extra: String? = nil) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(value).font(.title2.bold())
            Text(label).font(.caption).foregroundStyle(.secondary)
            if let extra { Text(extra).font(.caption2).foregroundStyle(Color.accentColor) }
        }
        .frame(maxWidth: .infinity, alignment: .leading).padding()
        .background(Color.accentColor.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))
    }

    private func section<C: View>(_ title: String, @ViewBuilder _ c: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 8) { Text(title).font(.headline); c() }
    }

    private func ranked(_ title: String, _ items: [RecapItem]) -> some View {
        section(title) {
            ForEach(Array(items.prefix(10).enumerated()), id: \.offset) { i, it in
                HStack {
                    Text("\(i + 1)").font(.headline.monospacedDigit()).frame(width: 26)
                    if it.local != nil || it.thumbnailUrl != nil {
                        CoverView(local: it.local, url: it.thumbnailUrl, size: 36)
                    }
                    VStack(alignment: .leading) {
                        Text(it.title).lineLimit(1)
                        if !it.subtitle.isEmpty { Text(it.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                    }
                    Spacer()
                    Text("\(it.count)").foregroundStyle(.secondary)
                }
            }
        }
    }
}
