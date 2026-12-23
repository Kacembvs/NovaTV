import Foundation
import SwiftData

/// Downloads a profile catalogue off the main thread and stores what changed (see CatalogWriter).
/// The UI always reads the saved catalogue.
@ModelActor
actor CatalogSync {
    typealias ProgressHandler = @Sendable (Int) async -> Void

    /// `automatic` refreshes wait until nothing is playing before each request to the provider.
    func sync(profileID: UUID, automatic: Bool = false, progress: ProgressHandler) async throws {
        let descriptor = FetchDescriptor<Profile>(predicate: #Predicate<Profile> { $0.id == profileID })
        guard let profile = try modelContext.fetch(descriptor).first else { throw NovaError("Profil introuvable.") }
        let url = profile.url
        let credentials = XtreamClient.Credentials(profile: profile)
        do {
            let count: Int
            switch profile.type {
            case .m3u: count = try await syncM3U(profile: profile, url: url, progress: progress)
            case .xtream:
                count = try await syncXtream(profileID: profileID, client: XtreamClient(credentials: credentials),
                                             automatic: automatic, progress: progress)
            }
            profile.contentCount = count
            profile.lastSyncAt = .now
            profile.lastSyncError = nil
            try modelContext.save()
        } catch {
            modelContext.rollback()
            if !Task.isCancelled {
                profile.lastSyncError = error.userMessage
                try? modelContext.save()
            }
            throw error
        }
    }

    private struct Groups {
        private(set) var order: [String] = []
        private var counts: [String: Int] = [:]
        mutating func declare(_ group: String) {
            if counts[group] == nil { order.append(group); counts[group] = 0 }
        }
        mutating func add(_ group: String) {
            declare(group)
            counts[group, default: 0] += 1
        }
        var list: [(name: String, count: Int)] {
            order.compactMap { name in counts[name].flatMap { $0 > 0 ? (name: name, count: $0) : nil } }
        }
    }

    /// Writes one section: a small first batch on the very first sync, so something shows quickly, then large ones.
    private func store(_ items: [CatalogItem], with writer: CatalogWriter, groups: inout Groups, total: inout Int,
                       progress: ProgressHandler) async throws {
        let planned = writer.plan(items)
        planned.forEach { groups.add($0.item.group) }
        var start = 0
        while start < planned.count {
            try Task.checkCancellation()
            let size = writer.isFirstSync && total == 0 ? 500 : 5_000
            let end = min(planned.count, start + size)
            try writer.write(planned[start..<end])
            total += end - start
            start = end
            await progress(total)
        }
    }

    private func syncM3U(profile: Profile, url raw: String, progress: ProgressHandler) async throws -> Int {
        guard let url = URL(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)) else { throw NovaError("Adresse de playlist invalide.") }
        var parser = M3UParser()
        var items: [ContentKind: [CatalogItem]] = [:]
        var received = 0
        let (bytes, response) = try await Http.session.bytes(from: url)
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw NovaError("Le serveur a répondu HTTP \(http.statusCode).")
        }
        for try await line in bytes.lines {
            guard let entry = parser.consume(line) else { continue }
            items[entry.kind, default: []].append(CatalogItem(kind: entry.kind, name: entry.name, group: entry.group,
                                                              logo: entry.logo, ref: entry.url, tvgID: entry.tvgID))
            received += 1
            if received % 1000 == 0 { await progress(received) }
        }
        guard received > 0 else { throw NovaError("La playlist ne contient aucune chaîne.") }
        let writer = try CatalogWriter(context: modelContext, profileID: profile.id)
        var groups: [ContentKind: Groups] = [:]
        var total = 0
        for kind in ContentKind.allCases {
            guard let list = items.removeValue(forKey: kind) else { continue }
            // M3U episodes are listed with the series.
            try await store(list, with: writer, groups: &groups[kind == .episode ? .series : kind, default: Groups()],
                            total: &total, progress: progress)
        }
        profile.playlistEPGURL = parser.epgURL
        return try writer.finish(groups: groups.mapValues(\.list))
    }

    private func syncXtream(profileID: UUID, client: XtreamClient, automatic: Bool, progress: ProgressHandler) async throws -> Int {
        func idle() async throws { if automatic { try await RefreshGate.awaitIdle() } }
        try await idle()
        try await client.authenticate()
        let writer = try CatalogWriter(context: modelContext, profileID: profileID)
        var groups: [ContentKind: [(name: String, count: Int)]] = [:]
        var total = 0

        func add(_ kind: ContentKind, categories action: String, items listAction: String,
                 build: ([String: Any], String) -> CatalogItem?) async throws {
            try await idle()
            let categories = try await client.orderedCategories(action)
            let names = Dictionary(categories.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
            var counter = Groups()
            categories.forEach { counter.declare($0.name) }
            let items = try await client.list(listAction).compactMap { item in
                build(item, XtreamClient.string(item["category_id"]).flatMap { names[$0] } ?? M3UParser.defaultGroup)
            }
            try await store(items, with: writer, groups: &counter, total: &total, progress: progress)
            groups[kind] = counter.list
        }

        func date(_ value: Any?) -> Date? {
            XtreamClient.string(value).flatMap(Double.init).map { Date(timeIntervalSince1970: $0) }
        }
        func nonEmpty(_ value: Any?) -> String? {
            XtreamClient.string(value).flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 }
        }

        try await add(.live, categories: "get_live_categories", items: "get_live_streams") { item, group in
            guard let id = XtreamClient.string(item["stream_id"]) else { return nil }
            // HLS output: Apple's player cannot read raw MPEG-TS live streams.
            return CatalogItem(kind: .live, name: nonEmpty(item["name"]) ?? "Chaîne \(id)", group: group,
                               logo: nonEmpty(item["stream_icon"]), ref: "live/\(id).m3u8", tvgID: nonEmpty(item["epg_channel_id"]))
        }
        try await add(.movie, categories: "get_vod_categories", items: "get_vod_streams") { item, group in
            guard let id = XtreamClient.string(item["stream_id"]) else { return nil }
            let ext = nonEmpty(item["container_extension"]) ?? "mp4"
            return CatalogItem(kind: .movie, name: nonEmpty(item["name"]) ?? "Film \(id)", group: group,
                               logo: nonEmpty(item["stream_icon"]), ref: "movie/\(id).\(ext)",
                               year: nonEmpty(item["year"]), rating: nonEmpty(item["rating"]), addedAt: date(item["added"]))
        }
        try await add(.series, categories: "get_series_categories", items: "get_series") { item, group in
            guard let id = XtreamClient.string(item["series_id"]) else { return nil }
            let release = nonEmpty(item["releaseDate"]) ?? nonEmpty(item["release_date"])
            return CatalogItem(kind: .series, name: nonEmpty(item["name"]) ?? "Série \(id)", group: group,
                               logo: nonEmpty(item["cover"]), ref: "\(xtreamSeriesPrefix)\(id)",
                               year: release.map { String($0.prefix(4)) }, rating: nonEmpty(item["rating"]),
                               addedAt: date(item["last_modified"]))
        }
        return try writer.finish(groups: groups)
    }
}

/// Observable state of catalogue refreshes, shown by the UI.
@MainActor
final class SyncCenter: ObservableObject {
    enum State: Equatable {
        case running(Int)
        case failed(String)
    }

    @Published private(set) var states: [UUID: State] = [:]
    private let container: ModelContainer
    private let epg: EPGStore
    private var tasks: [UUID: Task<Void, Never>] = [:]

    init(container: ModelContainer, epg: EPGStore) {
        self.container = container
        self.epg = epg
    }

    func isRunning(_ id: UUID) -> Bool {
        if case .running = states[id] { return true }
        return false
    }

    /// `automatic` refreshes wait for a quiet moment and stay invisible until they really start.
    func sync(_ profile: Profile, automatic: Bool = false) {
        let id = profile.id
        guard !isRunning(id) else { return }
        tasks[id]?.cancel()
        if !automatic { states[id] = .running(0) }
        let container = container
        tasks[id] = Task {
            do {
                if automatic {
                    try await RefreshGate.awaitIdle()
                    states[id] = .running(0)
                }
                let worker = CatalogSync(modelContainer: container)
                try await worker.sync(profileID: id, automatic: automatic) { count in
                    await MainActor.run { if !Task.isCancelled { self.states[id] = .running(count) } }
                }
                // Cancelled or replaced meanwhile: the state belongs to someone else.
                guard !Task.isCancelled else { return }
                states[id] = nil
                let recent = Date().addingTimeInterval(-6 * 3600)
                if !automatic || (profile.epgSyncedAt ?? .distantPast) < recent { await epg.refresh(profile) }
            } catch {
                guard !Task.isCancelled else { return }
                states[id] = .failed(error.userMessage)
            }
            if !Task.isCancelled { tasks[id] = nil }
        }
    }

    func cancel(_ id: UUID) {
        tasks[id]?.cancel()
        tasks[id] = nil
        states[id] = nil
    }
}
