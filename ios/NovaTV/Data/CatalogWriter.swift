import Foundation
import SwiftData

/// One entry of a downloaded catalogue, before it is compared with the saved one.
struct CatalogItem {
    var kind: ContentKind
    var name: String
    var group: String
    var logo: String?
    var ref: String
    var tvgID: String?
    var year: String?
    var rating: String?
    var addedAt: Date?

    fileprivate var contentHash: Int {
        Self.hash(kind.rawValue, name, group, logo, tvgID, year, rating, addedAt)
    }

    /// Only compared within one run: Swift changes the hash seed at every launch.
    fileprivate static func hash(_ kind: String, _ name: String, _ group: String, _ logo: String?, _ tvgID: String?,
                                 _ year: String?, _ rating: String?, _ addedAt: Date?) -> Int {
        var hasher = Hasher()
        hasher.combine(kind)
        hasher.combine(name)
        hasher.combine(group)
        hasher.combine(logo)
        hasher.combine(tvgID)
        hasher.combine(year)
        hasher.combine(rating)
        hasher.combine(addedAt.map { Int($0.timeIntervalSince1970.rounded()) })
        return hasher.finalize()
    }
}

/// Stores a downloaded catalogue by comparing it with the saved one, so only real changes are written
/// (same rules as Android's CatalogueWriter). Every save makes the visible lists load again: an unchanged
/// catalogue now saves nothing. Nothing is deleted before `finish`, so an interrupted download keeps the
/// saved catalogue. Synchronous on purpose: it must stay on the queue of its model context.
final class CatalogWriter {
    struct Planned {
        var item: CatalogItem
        var sortIndex: Int
    }

    private struct Saved {
        var id: PersistentIdentifier
        var kind: ContentKind
        var hash: Int
        var sortIndex: Int
    }

    private let context: ModelContext
    private let profileID: UUID
    private var saved: [String: Saved] = [:]
    private var seen = Set<String>()
    private var receivedKinds = Set<ContentKind>()
    private(set) var isFirstSync = true

    init(context: ModelContext, profileID: UUID) throws {
        self.context = context
        self.profileID = profileID
        let pageSize = 5_000
        var offset = 0
        while true {
            // A temporary context per page: a whole catalogue never stays in memory.
            let count = try autoreleasepool { () -> Int in
                let reader = ModelContext(context.container)
                var descriptor = FetchDescriptor<Content>(predicate: #Predicate<Content> { $0.profileID == profileID },
                                                          sortBy: [SortDescriptor(\.key)])
                descriptor.fetchLimit = pageSize
                descriptor.fetchOffset = offset
                let page = try reader.fetch(descriptor)
                for row in page {
                    let hash = CatalogItem.hash(row.kindRaw, row.name, row.group, row.logo, row.tvgID, row.year, row.rating, row.addedAt)
                    saved[row.ref] = Saved(id: row.persistentModelID, kind: row.kind, hash: hash, sortIndex: row.sortIndex)
                }
                return page.count
            }
            offset += count
            if count < pageSize { break }
        }
        isFirstSync = saved.isEmpty
    }

    /// Orders one section (all entries of one kind) and drops repeated addresses.
    func plan(_ items: [CatalogItem]) -> [Planned] {
        let unique = items.filter { seen.insert($0.ref).inserted }
        unique.forEach { receivedKinds.insert($0.kind) }
        let indices = Self.sortIndices(saved: unique.map { saved[$0.ref]?.sortIndex })
        return zip(unique, indices).map { Planned(item: $0, sortIndex: $1) }
    }

    func write(_ entries: ArraySlice<Planned>) throws {
        for entry in entries {
            let item = entry.item
            if let old = saved.removeValue(forKey: item.ref) {
                let changed = old.hash != item.contentHash
                guard changed || old.sortIndex != entry.sortIndex else { continue }
                if let row = context.model(for: old.id) as? Content {
                    row.sortIndex = entry.sortIndex
                    if changed {
                        row.kindRaw = item.kind.rawValue
                        row.name = item.name
                        row.searchName = item.name.searchFolded
                        row.group = item.group
                        row.logo = item.logo
                        row.tvgID = item.tvgID
                        row.year = item.year
                        row.rating = item.rating
                        row.addedAt = item.addedAt
                    }
                    continue
                }
            }
            context.insert(Content(profileID: profileID, kind: item.kind, name: item.name, group: item.group, logo: item.logo,
                                   ref: item.ref, tvgID: item.tvgID, sortIndex: entry.sortIndex, year: item.year,
                                   rating: item.rating, addedAt: item.addedAt))
        }
        if context.hasChanges { try context.save() }
    }

    /// Removes what the provider no longer offers, updates the groups and returns the catalogue size.
    /// A section that comes back completely empty is a server problem far more often than a real removal.
    func finish(groups: [ContentKind: [(name: String, count: Int)]]) throws -> Int {
        var kept = 0
        for entry in saved.values {
            if receivedKinds.contains(entry.kind) {
                context.delete(context.model(for: entry.id))
            } else {
                kept += 1
            }
        }
        let id = profileID
        let rows = try context.fetch(FetchDescriptor<ContentCategory>(predicate: #Predicate<ContentCategory> { $0.profileID == id }))
        var existing = Dictionary(rows.map { ("\($0.kindRaw)|\($0.name)", $0) }, uniquingKeysWith: { first, _ in first })
        for (kind, list) in groups where !list.isEmpty {
            for (order, group) in list.enumerated() {
                if let row = existing.removeValue(forKey: "\(kind.rawValue)|\(group.name)") {
                    if row.count != group.count { row.count = group.count }
                    if row.order != order { row.order = order }
                } else {
                    context.insert(ContentCategory(profileID: profileID, kind: kind, name: group.name, count: group.count, order: order))
                }
            }
        }
        for row in existing.values where !(groups[row.kind] ?? []).isEmpty { context.delete(row) }
        if context.hasChanges { try context.save() }
        return seen.count + kept
    }

    /// Positions for a section, moving as few saved entries as possible: entries already in the right
    /// relative order keep their number, the others are placed in the gaps left between them.
    static func sortIndices(saved: [Int?]) -> [Int] {
        let step = 1_024
        let kept = longestIncreasing(saved)
        guard let first = kept.first else { return saved.indices.map { $0 * step } }
        var result = saved.map { $0 ?? 0 }
        for position in 0..<first { result[position] = result[first] - step * (first - position) }
        for (a, b) in zip(kept, kept.dropFirst()) where b - a > 1 {
            let room = result[b] - result[a]
            let slots = b - a
            // No room left: number the whole section again, with gaps.
            guard room >= slots else { return saved.indices.map { $0 * step } }
            for position in (a + 1)..<b { result[position] = result[a] + room * (position - a) / slots }
        }
        if let last = kept.last {
            for position in (last + 1)..<max(saved.count, last + 1) { result[position] = result[last] + step * (position - last) }
        }
        return result
    }

    /// Positions of the longest strictly increasing run of saved numbers.
    private static func longestIncreasing(_ values: [Int?]) -> [Int] {
        var tails: [Int] = []
        var previous = [Int](repeating: -1, count: values.count)
        for (position, value) in values.enumerated() {
            guard let value else { continue }
            var low = 0, high = tails.count
            while low < high {
                let middle = (low + high) / 2
                if values[tails[middle]]! < value { low = middle + 1 } else { high = middle }
            }
            if low > 0 { previous[position] = tails[low - 1] }
            if low == tails.count { tails.append(position) } else { tails[low] = position }
        }
        var result: [Int] = []
        var position = tails.last ?? -1
        while position >= 0 {
            result.append(position)
            position = previous[position]
        }
        return result.reversed()
    }
}
