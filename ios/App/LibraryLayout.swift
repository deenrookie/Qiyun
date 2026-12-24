import Foundation

// Use the app window, not the physical screen. A Stage Manager resize must
// not recreate the navigation stack, the selection or the backup queue.
struct LibraryLayout: Equatable {
    let width: CGFloat
    let tablet: Bool

    var sidebar: CGFloat {
        guard tablet, width >= 700 else { return 0 }
        return width >= 960 ? 224 : 78
    }
    var expanded: Bool { sidebar > 100 }
    var content: CGFloat { max(0, width - sidebar) }
    var gutter: CGFloat { sidebar > 0 ? 22 : 16 }
    var bottom: CGFloat { sidebar > 0 ? 28 : 105 }
    var splitVault: Bool { tablet && content >= 716 }
    var fileColumns: Int { tablet && content >= 800 ? 2 : 1 }
    var albumColumns: Int { tablet ? min(3, max(1, Int(content / 340))) : 1 }
    var poster: CGFloat {
        let available = max(0, content - 2 * gutter)
        guard tablet, available >= 510 else { return min(302, available) }
        let count = max(2, Int((available + 12) / 294))
        return floor((available + 12) / CGFloat(count)) - 12
    }

    // Store a density preference, not a count tied to a particular window.
    func columns(_ preference: Int) -> Int {
        let base = [2, 3, 5].contains(preference) ? preference : 2
        guard tablet, content >= 510 else { return base }
        let edge: CGFloat = base == 2 ? 180 : (base == 3 ? 132 : 92)
        return min(18, max(base, Int((content / edge).rounded())))
    }
}
