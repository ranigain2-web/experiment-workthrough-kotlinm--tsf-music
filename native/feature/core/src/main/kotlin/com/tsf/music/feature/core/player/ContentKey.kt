package com.tsf.music.feature.core.player

import com.tsf.music.core.model.Track
import com.tsf.music.core.network.recordingKey

/**
 * TS `contentKeyOf(track)` (`src/storage/appTables.ts`): the ONE place UI
 * surfaces derive content keys. Delegates to the canonical recordingKey so
 * bookmarks and memory tags survive provider re-listings.
 */
fun contentKeyOf(track: Track): String = recordingKey(track)
