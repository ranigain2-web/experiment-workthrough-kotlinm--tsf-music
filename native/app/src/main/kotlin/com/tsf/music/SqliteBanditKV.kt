package com.tsf.music

import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.Arm
import com.tsf.music.core.mindbeat.BanditKV

/**
 * Production bandit arm persistence over the `mindbeat.db` KV table.
 * Arms round-trip through [LedgerKvCodec]'s type-tagged envelope, so the
 * stateful Thompson-sampling store survives app restarts on the same real
 * SQLite file as the ledger (single owner, serialized behind the store mutex
 * on write paths).
 */
class SqliteBanditKV(private val db: MindbeatDb) : BanditKV {

    override suspend fun get(key: String): Map<String, Arm>? {
        val raw = db.kvGet(key) ?: return null
        val decoded = LedgerKvCodec.decode(raw) as? Map<*, *> ?: return null
        return decoded.entries.mapNotNull { (k, v) ->
            (v as? Arm)?.let { arm -> k.toString() to Arm(arm.alpha, arm.beta, arm.ts) }
        }.toMap(LinkedHashMap())
    }

    override suspend fun set(key: String, value: Map<String, Arm>) {
        // Encode a defensive copy so later in-memory mutation of the caller's
        // map never leaks into the persisted snapshot.
        db.kvSet(key, LedgerKvCodec.encode(value.mapValues { (_, a) -> Arm(a.alpha, a.beta, a.ts) }))
    }
}
