import Foundation

extension Query {
    var fileList: Bool { ["all", "trash", "search", "doc", "recent"].contains(mode) }
}

// Keep server offsets separate from visible rows. Backups can insert newer
// photos ahead of an offset, so two consecutive pages may overlap.
struct TimelinePages {
    private var seen = Set<String>()
    private let calendar = Calendar.current
    private(set) var offset = 0
    private(set) var hasMore = false
    private(set) var days = [Date: [Item]]()
    private(set) var dates = [Date]()
    private(set) var nearEnd = Set<String>()

    mutating func append(_ page: Page, for query: Query) -> [Item] {
        offset += page.items.count
        hasMore = !page.items.isEmpty && offset < page.total
        let added = page.items.filter { seen.insert($0.id).inserted }
        nearEnd.removeAll(keepingCapacity: true)
        if query.fileList {
            if hasMore { nearEnd.formUnion(added.suffix(24).map(\.id)) }
            return added
        }
        // Only group incoming rows. SwiftUI can redraw for every backup tick.
        for row in added {
            days[calendar.startOfDay(for: row.date), default: []].append(row)
        }
        if dates.count != days.count { dates = days.keys.sorted(by: >) }
        if hasMore {
            // Use display order, including pages that straddle several days.
            for date in dates.reversed() {
                guard let group = days[date] else { continue }
                nearEnd.formUnion(group.suffix(24 - nearEnd.count).map(\.id))
                if nearEnd.count == 24 { break }
            }
        }
        return added
    }
}
