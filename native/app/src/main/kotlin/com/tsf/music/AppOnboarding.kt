package com.tsf.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.BrutalSpec
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.TrustKeys
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.ui.PulseChip
import com.tsf.music.feature.core.contracts.SEARCH_GENRES
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * F10 — the app's overlay gate: What's New exactly once per release
 * (store-keyed), then the onboarding flow gated on the mindbeat brain being
 * ready (profile restore raced against a 4s timeout), name → artists
 * (min 3, max 12) → genres, persisted as Trust KV seeds + the onboardingDone
 * key (kv dual-write: TsfStore KV + ledger KV) and a deferred profile rebuild.
 * Modals never stack: onboarding only starts after What's New closes, and the
 * dismissed state is polled while the gate is up (600ms × 50, TS parity).
 */
@Composable
fun AppWhatsNewOnboardingGate(runtime: TsfContainer.Runtime, toast: com.tsf.music.feature.core.components.ToastController) {
    val store = runtime.store
    val kv = runtime.kv
    val scope = rememberCoroutineScope()
    var showWhatsNew by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(false) }
    var overlay by remember { mutableStateOf<String?>(null) } // "whatsnew" | "onboarding" | null

    LaunchedEffect(Unit) {
        showWhatsNew = !store.hasDismissedWhatsNew() && !store.hasSeenWhatsNew()
        val onboardingDone = kv.get(ONBOARDING_DONE_KEY) == "1" || runtime.ledgerStore.getKV<String?>(ONBOARDING_DONE_LEDGER_KEY) == "1"
        if (showWhatsNew) {
            overlay = "whatsnew"
        } else if (!onboardingDone) {
            // Mindbeat-ready race: profile restore vs 4s timeout (F10).
            kotlinx.coroutines.withTimeoutOrNull(4_000) { runtime.warmUp() }
            overlay = "onboarding"
        }
    }

    when (overlay) {
        "whatsnew" -> {
            // Poll the dismissed key while the dialog is up so modals never
            // stack (TS: 600ms × 50).
            LaunchedEffect(Unit) {
                repeat(50) {
                    kotlinx.coroutines.delay(600)
                    if (store.hasDismissedWhatsNew()) {
                        overlay = if (kv.get(ONBOARDING_DONE_KEY) == "1") null else "onboarding"
                        return@LaunchedEffect
                    }
                }
            }
            AppWhatsNewDialog(
                onContinue = {
                    store.markWhatsNewSeen()
                    store.markWhatsNewDismissed()
                    val done = kv.get(ONBOARDING_DONE_KEY) == "1"
                    overlay = if (done) null else "onboarding"
                },
            )
        }
        "onboarding" -> {
            if (runtime.brainDisabled) {
                // Kill switch on: never trap the user behind onboarding.
                overlay = null
            } else {
                AppOnboardingFlow(
                    runtime = runtime,
                    onFinish = { name, seeds, genres ->
                        scope.launch {
                            val now = runtime.now()
                            runtime.ledgerStore.setKV(TrustKeys.ONBOARDING_SEEDS, seeds)
                            runtime.ledgerStore.setKV(TrustKeys.ONBOARDING_GENRES, genres)
                            runtime.ledgerStore.setKV(TrustKeys.ONBOARDING_SEED_TS, now)
                            // Dual-write the done marker (store KV + ledger KV).
                            kv.set(ONBOARDING_DONE_KEY, "1")
                            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")
                            name.takeIf { it.isNotBlank() }?.let { kv.set(USER_NAME_KEY, it) }
                            com.tsf.music.core.mindbeat.deferProfileRebuild(
                                runtime.ledgerStore,
                                runtime.scope,
                                now,
                            ) { rebuilt -> runtime.profile.value = rebuilt }
                            toast.show("ONBOARDING COMPLETE")
                        }
                        overlay = null
                    },
                    onSkip = {
                        scope.launch {
                            kv.set(ONBOARDING_DONE_KEY, "1")
                            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")
                        }
                        overlay = null
                    },
                )
            }
        }
    }
}

@Composable
private fun AppWhatsNewDialog(onContinue: () -> Unit) {
    OverlayCard {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Kicker(text = "WHAT'S NEW", dot = true)
            Spacer(Modifier.height(10.dp))
            OutlineText(text = "v6.0.0", outline = 1.5.dp)
            Spacer(Modifier.height(10.dp))
            listOf(
                "NATIVE REBUILD · Kotlin + Compose",
                "EVERYTHING UNLOCKED · NOTHING TO PAY",
                "ON-DEVICE INTELLIGENCE · NEVER UPLOADED",
            ).forEach { line ->
                MonoText(text = line, size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.ink60)
                Spacer(Modifier.height(4.dp))
            }
            Spacer(Modifier.height(12.dp))
            Brutal(onClick = onContinue, modifier = Modifier.testTag("whatsnew-continue")) {
                MonoText(
                    text = "CONTINUE",
                    size = PulseTokens.TYPE_MONO_SM.sp,
                    color = PulseColors.onInk,
                    bold = true,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun AppOnboardingFlow(
    runtime: TsfContainer.Runtime,
    onFinish: (name: String, seeds: List<String>, genres: List<String>) -> Unit,
    onSkip: () -> Unit,
) {
    var step by remember { mutableStateOf(0) }
    var name by remember { mutableStateOf("") }
    var seeds by remember { mutableStateOf(listOf<String>()) }
    var genres by remember { mutableStateOf(listOf<String>()) }

    OverlayCard {
        Column(
            modifier = Modifier
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            when (step) {
                0 -> {
                    Kicker(text = "ONBOARDING · 1 OF 3", dot = true)
                    Spacer(Modifier.height(10.dp))
                    OutlineText(text = "WHAT SHOULD WE CALL YOU?", outline = 1.2.dp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(40) },
                        singleLine = true,
                        label = { MonoText("NAME (OPTIONAL)", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.ink40) },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("onb-name-input"),
                    )
                    Spacer(Modifier.height(14.dp))
                    Brutal(onClick = { step = 1 }, modifier = Modifier.testTag("onb-continue")) {
                        MonoText("NEXT", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.onInk, bold = true, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                    }
                }
                1 -> {
                    Kicker(text = "ONBOARDING · 2 OF 3", dot = true)
                    Spacer(Modifier.height(10.dp))
                    OutlineText(text = "PICK 3–12 ARTISTS", outline = 1.2.dp)
                    Spacer(Modifier.height(8.dp))
                    MonoText(
                        text = "PICKED ${seeds.size} · MIN 3",
                        size = PulseTokens.TYPE_MONO_SM.sp,
                        color = PulseColors.ink60,
                    )
                    Spacer(Modifier.height(12.dp))
                    OnboardingArtistPicker(
                        runtime = runtime,
                        picked = seeds,
                        onToggle = { artist ->
                            seeds = if (artist in seeds) {
                                seeds - artist
                            } else if (seeds.size < 12) {
                                seeds + artist
                            } else {
                                seeds
                            }
                        },
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Brutal(onClick = { step = 0 }) {
                            MonoText("BACK", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.onInk, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                        }
                        if (seeds.size >= 3) {
                            Brutal(onClick = { step = 2 }, modifier = Modifier.testTag("onb-continue")) {
                                MonoText("NEXT", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.onInk, bold = true, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                            }
                        }
                    }
                }
                else -> {
                    Kicker(text = "ONBOARDING · 3 OF 3", dot = true)
                    Spacer(Modifier.height(10.dp))
                    OutlineText(text = "PICK YOUR GENRES", outline = 1.2.dp)
                    Spacer(Modifier.height(8.dp))
                    MonoText(
                        text = "PICKED ${genres.size}",
                        size = PulseTokens.TYPE_MONO_SM.sp,
                        color = PulseColors.ink60,
                    )
                    Spacer(Modifier.height(12.dp))
                    SEARCH_GENRES.forEach { genre ->
                        val picked = genre.label in genres
                        PulseChip(
                            label = genre.label,
                            active = picked,
                            onClick = {
                                genres = if (picked) genres - genre.label else genres + genre.label
                            },
                            modifier = Modifier.padding(vertical = 2.dp).testTag("onb-genre"),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Brutal(onClick = onSkip) {
                            MonoText("SKIP", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.onInk, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                        }
                        if (genres.isNotEmpty()) {
                            Brutal(
                                onClick = { onFinish(name, seeds, genres) },
                                // The finish button carries the onb-continue
                                // tag so the E2E lab's onboarding walk (and
                                // any a11y driver) completes the flow.
                                modifier = Modifier.testTag("onb-continue"),
                            ) {
                                MonoText("FINISH", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.onInk, bold = true, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingArtistPicker(
    runtime: TsfContainer.Runtime,
    picked: List<String>,
    onToggle: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()

    // Auto-offered trending artists (the TS onboarding default pool) — real
    // catalog candidates, no fabricated rows.
    LaunchedEffect(Unit) {
        found = onboardingTrendingArtistNames(runtime.catalog)
    }

    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        singleLine = true,
        label = { MonoText("SEARCH ARTISTS", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.ink40) },
        keyboardOptions = KeyboardOptions.Default,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().testTag("onb-artist-input"),
    )
    Spacer(Modifier.height(8.dp))
    Brutal(
        onClick = {
            if (query.trim().length >= 3) {
                scope.launch {
                    found = onboardingSearchArtistNames(runtime.catalog, query.trim())
                }
            }
        },
        modifier = Modifier.testTag("onb-artist-search"),
    ) {
        MonoText("SEARCH", size = PulseTokens.TYPE_MONO_SM.sp, color = PulseColors.onInk, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
    Spacer(Modifier.height(10.dp))
    if (found.isEmpty()) {
        MonoText(
            text = "NO ARTISTS FOUND — TRY ANOTHER SPELLING",
            size = PulseTokens.TYPE_MONO_SM.sp,
            color = PulseColors.ink40,
        )
    }
    found.forEach { artist ->
        PulseChip(
            label = artist,
            active = artist in picked,
            onClick = { onToggle(artist) },
            modifier = Modifier.padding(vertical = 2.dp).testTag("onb-artist"),
        )
    }
}

@Composable
private fun OverlayCard(content: @Composable () -> Unit) {
    // A real modal: full-screen scrim, the bordered paper card centered.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color(0x66000000))
            .testTag("app-overlay"),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(PulseColors.paper)
                .border(width = PulseTokens.BORDER_HARD.dp, color = PulseColors.ink),
        ) { content() }
    }
}

internal suspend fun onboardingTrendingArtistNames(catalog: CatalogApi): List<String> =
    bestEffortSuspend("onboarding.trending.artists", emptyList<Track>()) { catalog.trending(20) }
        .map { it.artist }
        .distinct()
        .filter { it.isNotBlank() }
        .take(12)

internal suspend fun onboardingSearchArtistNames(catalog: CatalogApi, query: String): List<String> =
    bestEffortSuspend("onboarding.search.artists", emptyList<Track>()) { catalog.search(query, 20) }
        .map { it.artist }
        .distinct()
        .filter { it.isNotBlank() }
        .take(12)

internal const val ONBOARDING_DONE_KEY = "tsf.onboardingDone"
internal const val ONBOARDING_DONE_LEDGER_KEY = "onboardingDone"
internal const val USER_NAME_KEY = "tsf.userName"
