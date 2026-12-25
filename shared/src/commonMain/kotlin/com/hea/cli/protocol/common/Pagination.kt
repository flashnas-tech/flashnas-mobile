package com.hea.cli.protocol.common

data class PageRequest(val page: Int = 1, val perPage: Int = 30) {
    init {
        require(page >= 1)
        require(perPage >= 1)
    }
}

data class Page<T>(
    val items: List<T>,
    val page: Int,
    val perPage: Int,
    val totalItems: Long? = null,
    val totalPages: Int? = null,
)

enum class SortDirection { ASCENDING, DESCENDING }
