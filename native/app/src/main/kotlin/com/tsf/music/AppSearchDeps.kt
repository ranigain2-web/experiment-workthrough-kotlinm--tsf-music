package com.tsf.music

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.mindbeat.LedgerStore
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.artistAffinity
import com.tsf.music.core.mindbeat.lookupBakedFeatures
import com.tsf.music.core.search.EngineDeps
import com.tsf.music.core.search.LearnEvent
import com.tsf.music.core.search.SessionVibe
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's real search EngineDeps: fragment/lexicon KV through the fixed
 * typed ledger codec, engagement events straight from the ledger (prefetch
 * passes learning-disabled deps so it never writes — G5), onboarding-free
 * affinity from the live profile, muted artists from corrections, session
 * vibe from the live session brain and track energy from the baked feature
 * table.
 */
class AppSearchDeps(
    private val store: TsfStore,
    private val ledger: EventLedger,
    private val ledgerStore: LedgerStore,
    private val profile: StateFlow<TasteProfile>,
    private val session: SessionBrain,
    private val brainFlag: BrainFlag,
) : EngineDeps {

    override suspend fun <T> kvGet(key: String): T? = ledgerStore.getKV(key)

    override suspend fun kvSet(key: String, value: Any?) {
        ledgerStore.setKV(key, value)
    }

    override suspend fun eventsSince(ts: Long): List<LearnEvent> =
        ledger.getEventsSince(ts).map { event ->
            LearnEvent(
                type = event.type.wire,
                ts = event.ts,
                trackId = event.trackId,
                payload = event.payload,
            )
        }

    override fun disabled(): Boolean = brainFlag.disabled

    override suspend fun recentSearches(): List<String> = store.getRecentSearches()

    override fun artistAffinity(artist: String): Double =
        artistAffinity(profile.value, artist, System.currentTimeMillis())

    override fun mutedArtists(): Set<String> =
        profile.value.corrections.mutedArtists.toSet()

    override fun sessionVibe(): SessionVibe? {
        val state = session.state
        if (state.window.isEmpty()) return null
        val target = state.energyTrajectory.lastOrNull() ?: 0.5
        return SessionVibe(targetEnergy = target)
    }

    override fun trackEnergy(title: String, artist: String): Double? =
        lookupBakedFeatures(title, artist)?.e
}
