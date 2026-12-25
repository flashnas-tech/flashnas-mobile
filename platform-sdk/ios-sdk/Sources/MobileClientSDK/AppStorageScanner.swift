import Foundation

/// Measures regular files in the caller's private data container. No file contents are loaded.
/// Kept separate from cleanup: counting bytes never grants permission to delete them.
struct AppStorageScanner {
    static func dataBytes(root: URL, cancelled: () throws -> Void) throws -> Int64 {
        let manager = FileManager.default
        let rootValues = try root.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard rootValues.isDirectory == true, rootValues.isSymbolicLink != true else { throw CocoaError(.fileReadUnknown) }
        let keys: Set<URLResourceKey> = [.isSymbolicLinkKey, .isRegularFileKey, .fileSizeKey, .fileResourceIdentifierKey, .linkCountKey]
        var enumerationError: Error?
        guard let entries = manager.enumerator(at: root, includingPropertiesForKeys: Array(keys), options: [], errorHandler: { _, error in
            // Concurrent deletion is expected; unreadable directories are not empty directories.
            if (error as NSError).domain == NSCocoaErrorDomain && (error as NSError).code == NSFileNoSuchFileError { return true }
            enumerationError = error
            return false
        }) else { throw CocoaError(.fileReadUnknown) }
        var total: Int64 = 0
        var identities = Set<AnyHashable>()
        for case let file as URL in entries {
            try cancelled()
            try autoreleasepool {
                do {
                    let values = try file.resourceValues(forKeys: keys)
                    // FileManager enumeration does not follow symbolic links. Calling skipDescendants
                    // on a non-directory can skip the following real directory on Foundation.
                    if values.isSymbolicLink == true { return }
                    guard values.isRegularFile == true else { return }
                    if (values.linkCount ?? 1) > 1, let identity = values.fileResourceIdentifier as? AnyHashable,
                       !identities.insert(identity).inserted { return }
                    guard let size = values.fileSize, size >= 0 else { throw CocoaError(.fileReadUnknown) }
                    let sum = total.addingReportingOverflow(Int64(size))
                    guard !sum.overflow else { throw CocoaError(.fileReadTooLarge) }
                    total = sum.partialValue
                } catch {
                    if (error as NSError).domain == NSCocoaErrorDomain && (error as NSError).code == NSFileNoSuchFileError { return }
                    throw error
                }
            }
        }
        try cancelled()
        if let enumerationError { throw enumerationError }
        return total
    }
}
