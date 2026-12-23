import SwiftData
import XCTest
@testable import NovaTV

final class CatalogWriterTests: XCTestCase {
    private let profileID = UUID()

    private func makeContext() throws -> ModelContext {
        ModelContext(try ModelContainer(for: Schema(NovaSchema.models), configurations: ModelConfiguration(isStoredInMemoryOnly: true)))
    }

    private func item(_ ref: String, kind: ContentKind = .movie, logo: String? = nil) -> CatalogItem {
        CatalogItem(kind: kind, name: ref, group: "G", logo: logo, ref: ref)
    }

    @discardableResult
    private func sync(_ sections: [[CatalogItem]], in context: ModelContext) throws -> Int {
        let writer = try CatalogWriter(context: context, profileID: profileID)
        var groups: [ContentKind: [(name: String, count: Int)]] = [:]
        for section in sections {
            let planned = writer.plan(section)
            try writer.write(planned[...])
            if let kind = section.first?.kind { groups[kind] = [(name: "G", count: planned.count)] }
        }
        return try writer.finish(groups: groups)
    }

    private func rows(_ context: ModelContext) throws -> [Content] {
        try ModelContext(context.container).fetch(FetchDescriptor<Content>(sortBy: [SortDescriptor(\.sortIndex)]))
    }

    func testOnlyDifferencesAreAppliedAndOrderFollowsTheProvider() throws {
        let context = try makeContext()
        try sync([[item("a"), item("b"), item("c")]], in: context)
        let before = Dictionary(uniqueKeysWithValues: try rows(context).map { ($0.ref, ($0.persistentModelID, $0.sortIndex)) })
        XCTAssertEqual(try sync([[item("new"), item("a"), item("c", logo: "http://logo")]], in: context), 3)
        let after = try rows(context)
        XCTAssertEqual(after.map(\.ref), ["new", "a", "c"])
        XCTAssertEqual(after[1].persistentModelID, before["a"]?.0)
        XCTAssertEqual(after[1].sortIndex, before["a"]?.1)
        XCTAssertEqual(after[2].persistentModelID, before["c"]?.0)
        XCTAssertEqual(after[2].logo, "http://logo")
    }

    func testInterruptedDownloadAndEmptySectionKeepTheSavedCatalogue() throws {
        let context = try makeContext()
        try sync([[item("live", kind: .live)], [item("film"), item("film2")]], in: context)
        let interrupted = try CatalogWriter(context: context, profileID: profileID)
        try interrupted.write(interrupted.plan([item("film")])[...])
        XCTAssertEqual(try rows(context).count, 3)
        XCTAssertEqual(try sync([[item("live", kind: .live), item("live", kind: .live)], []], in: context), 3)
        XCTAssertEqual(Set(try rows(context).map(\.ref)), ["live", "film", "film2"])
        XCTAssertEqual(try context.fetch(FetchDescriptor<ContentCategory>()).count, 2)
    }

    func testPositionsMoveAsLittleAsPossible() {
        XCTAssertEqual(CatalogWriter.sortIndices(saved: [nil, nil, nil]), [0, 1024, 2048])
        XCTAssertEqual(CatalogWriter.sortIndices(saved: [nil, 0, 1024]), [-1024, 0, 1024])
        // An old entry moved to the front is the only one renumbered.
        XCTAssertEqual(CatalogWriter.sortIndices(saved: [9000, 0, 1024]), [-1024, 0, 1024])
        XCTAssertEqual(CatalogWriter.sortIndices(saved: [0, nil, 1024, nil]), [0, 512, 1024, 2048])
        // Older versions numbered without gaps: the whole section is numbered again once.
        XCTAssertEqual(CatalogWriter.sortIndices(saved: [0, nil, 1]), [0, 1024, 2048])
        XCTAssertEqual(CatalogWriter.sortIndices(saved: []), [])
    }
}
