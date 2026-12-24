package com.tsf.music

import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.getArtistTracks
import com.tsf.music.core.network.getTrending
import com.tsf.music.core.network.searchSaavn

/**
 * Real CatalogApi over the live SAAVN catalog (search / artistTracks /
 * trending). This is the seam every MINDBEAT L5 surface calls to draw
 * candidates — the same provider family the search engine uses. Failures
 * degrade to an honest empty pool (G4: a supplemental failure never takes
 * the primary catalog down).
 */
class AppCatalogApi : CatalogApi {

    override suspend fun search(query: String, limit: Int): List<Track> =
        SafetyFilter.filterClean(searchSaavn(query, limit))

    override suspend fun artistTracks(artist: String, limit: Int): List<Track> =
        getArtistTracks(artist, limit)

    override suspend fun trending(limit: Int): List<Track> =
        getTrending(limit)
}
