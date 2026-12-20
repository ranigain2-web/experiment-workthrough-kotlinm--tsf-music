package com.tsf.music.core.audio

/**
 * D11 — Smart Queue Reordering ("Shuffle by Vibe"), verbatim port of
 * `src/player/queueOptimizer.ts`. Greedy nearest-neighbor walk over
 * energy with the 0.25 cadence bound enforced DURING selection; pinned
 * rows keep exact slots; honest largestStep includes the seed step.
 */
data class OptimizeResult<T>(
    val order: List<T>,
    val largestStep: Double,
    val pinnedKept: Int,
)

object QueueOptimizerCore {
    fun energyOf(trackId: String, features: Map<String, Double>): Double {
        val e = features[trackId]
        return if (e != null && e.isFinite()) Math.max(0.0, Math.min(1.0, e)) else QueueVibeConfig.MISSING_ENERGY
    }

    fun <T> largestEnergyStep(
        order: List<T>,
        features: Map<String, Double>,
        idOf: (T) -> String,
    ): Double {
        var max = 0.0
        for (i in 1 until order.size) {
            val d = Math.abs(
                energyOf(idOf(order[i]), features) - energyOf(idOf(order[i - 1]), features),
            )
            if (d > max) max = d
        }
        return Math.round(max * 1000.0) / 1000.0
    }

    fun <T> optimize(
        tracks: List<T>,
        features: Map<String, Double>,
        pinned: List<String>,
        seedEnergy: Double?,
        idOf: (T) -> String,
    ): OptimizeResult<T> {
        val pinnedSet = pinned.toSet()
        val pinnedKept = tracks.count { pinnedSet.contains(idOf(it)) }
        val result = arrayOfNulls<Any?>(tracks.size)
        val remaining = ArrayList<T>()
        tracks.forEachIndexed { i, t ->
            if (pinnedSet.contains(idOf(t))) result[i] = t else remaining.add(t)
        }

        var current = if (seedEnergy != null && seedEnergy.isFinite()) {
            Math.max(0.0, Math.min(1.0, seedEnergy))
        } else if (remaining.isNotEmpty()) {
            remaining.sumOf { energyOf(idOf(it), features) } / remaining.size
        } else {
            QueueVibeConfig.MISSING_ENERGY
        }

        for (i in result.indices) {
            if (result[i] != null) continue
            if (remaining.isEmpty()) break
            var bestIdx = 0
            var bestDist = Double.POSITIVE_INFINITY
            var bestWithinBoundIdx = -1
            var bestWithinBoundDist = Double.POSITIVE_INFINITY
            for (j in remaining.indices) {
                val d = Math.abs(energyOf(idOf(remaining[j]), features) - current)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = j
                }
                if (d <= CADENCE_AI_MAX_ENERGY_STEP + 1e-9 && d < bestWithinBoundDist) {
                    bestWithinBoundDist = d
                    bestWithinBoundIdx = j
                }
            }
            val picked = remaining.removeAt(if (bestWithinBoundIdx >= 0) bestWithinBoundIdx else bestIdx)
            result[i] = picked
            current = energyOf(idOf(picked), features)
        }

        @Suppress("UNCHECKED_CAST")
        val order = result.filter { it != null }.map { it as T }
        val walkMax = largestEnergyStep(order, features, idOf)
        val seedStep = if (seedEnergy != null && seedEnergy.isFinite() && order.isNotEmpty()) {
            Math.abs(
                energyOf(idOf(order[0]), features) -
                    Math.max(0.0, Math.min(1.0, seedEnergy)),
            )
        } else {
            0.0
        }
        return OptimizeResult(
            order = order,
            largestStep = Math.round(Math.max(walkMax, seedStep) * 1000.0) / 1000.0,
            pinnedKept = pinnedKept,
        )
    }

    fun stepWithinBound(largestStep: Double): Boolean =
        largestStep <= CADENCE_AI_MAX_ENERGY_STEP + 1e-9
}

object LikeBatchCore {
    fun <T> pickUnfavorited(
        tracks: List<T>,
        favoriteIds: Set<String>,
        idOf: (T) -> String,
    ): List<T> {
        val seen = HashSet<String>()
        val fresh = ArrayList<T>()
        for (t in tracks) {
            val id = idOf(t)
            if (id.isEmpty()) continue
            if (favoriteIds.contains(id)) continue
            if (!seen.add(id)) continue
            fresh.add(t)
        }
        return fresh
    }
}
