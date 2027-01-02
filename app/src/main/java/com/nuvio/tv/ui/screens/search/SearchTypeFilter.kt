package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType

enum class SearchTypeFilter {
    ALL,
    MOVIES,
    SERIES,
}

internal fun filterSearchCatalogRows(
    rows: List<CatalogRow>,
    filter: SearchTypeFilter,
): List<CatalogRow> {
    if (filter == SearchTypeFilter.ALL) return rows
    return rows.filter { row ->
        val api = row.apiType.trim().lowercase()
        when (filter) {
            SearchTypeFilter.ALL -> true
            SearchTypeFilter.MOVIES -> row.type == ContentType.MOVIE || api == "movie"
            SearchTypeFilter.SERIES -> row.type == ContentType.SERIES ||
                api == "series" ||
                api == "tv" ||
                api == "anime"
        }
    }
}
