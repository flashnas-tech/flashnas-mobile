package com.hea.cli.common.storage

/** File ownership supplied by platform adapters, summed once by common business rules. */
enum class LocalStorageCategory { CACHE, SAVED, TRANSFER, OTHER, UNKNOWN }
data class LocalStorageFile(val identity: String, val bytes: Long, val category: LocalStorageCategory, val reclaimable: Boolean = false) {
    init { require(identity.isNotBlank() && bytes >= 0); require(!reclaimable || category == LocalStorageCategory.CACHE) }
}
object LocalStorageAccounting {
    fun summarize(at: Long, files: List<LocalStorageFile>): AppStorageUsage {
        val unique = linkedMapOf<String, LocalStorageFile>()
        for (file in files) {
            val old = unique[file.identity]
            require(old == null || old == file) { "storage_snapshot_changed" }
            unique[file.identity] = file
        }
        fun sum(rows: Collection<LocalStorageFile>): Long = rows.fold(0L) { n, f ->
            require(Long.MAX_VALUE - n >= f.bytes) { "storage_size_overflow" }; n + f.bytes
        }
        sum(unique.values) // Validate the total too, not only individual categories.
        fun amount(kind: LocalStorageCategory) = sum(unique.values.filter { it.category == kind })
        return AppStorageUsage(at, null, amount(LocalStorageCategory.SAVED), amount(LocalStorageCategory.CACHE),
            amount(LocalStorageCategory.TRANSFER), amount(LocalStorageCategory.OTHER), sum(unique.values.filter { it.reclaimable }),
            amount(LocalStorageCategory.UNKNOWN), unique.values.none { it.category == LocalStorageCategory.UNKNOWN })
    }
}
