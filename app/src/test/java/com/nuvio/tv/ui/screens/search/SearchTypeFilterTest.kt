package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTypeFilterTest {

    private fun row(id: String, type: ContentType, apiType: String) = CatalogRow(
        addonId = "addon",
        addonName = "Addon",
        addonBaseUrl = "https://addon.example",
        catalogId = id,
        catalogName = id,
        type = type,
        items = emptyList(),
        rawType = apiType,
    )

    @Test
    fun filtersMoviesAndSeriesInMemoryWithoutDroppingAnimeFromSeries() {
        val movie = row("m1", ContentType.MOVIE, "movie")
        val series = row("s1", ContentType.SERIES, "series")
        val anime = row("a1", ContentType.UNKNOWN, "anime")
        val tv = row("t1", ContentType.UNKNOWN, "tv")
        val all = listOf(movie, series, anime, tv)

        assertEquals(all, filterSearchCatalogRows(all, SearchTypeFilter.ALL))
        assertEquals(listOf("m1"), filterSearchCatalogRows(all, SearchTypeFilter.MOVIES).map { it.catalogId })
        assertEquals(listOf("s1", "a1", "t1"), filterSearchCatalogRows(all, SearchTypeFilter.SERIES).map { it.catalogId })
    }
}
