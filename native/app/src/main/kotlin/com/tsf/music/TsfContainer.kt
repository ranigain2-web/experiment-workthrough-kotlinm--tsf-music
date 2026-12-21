package com.tsf.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import com.tsf.music.core.audio.AudioLog
import com.tsf.music.core.audio.ControllerDeps
import com.tsf.music.core.audio.DebouncedQueueSaver
import com.tsf.music.core.audio.EventLedgerPlayerBridge
import com.tsf.music.core.audio.HiddenPoWebViewHost
import com.tsf.music.core.audio.Media3AudioEngine
import com.tsf.music.core.audio.PlaybackServiceCore
import com.tsf.music.core.audio.PlayerControllerCore
import com.tsf.music.core.audio.ServiceDeps
import com.tsf.music.core.audio.createAndroidQueueSaver
import com.tsf.music.core.audio.restorePersistedQueue
import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.AppContentDb
import com.tsf.music.core.database.ContentStore
import com.tsf.music.core.database.ContentStoreImpl
import com.tsf.music.core.database.DatabaseRuntime
import com.tsf.music.core.database.DownloadManager
import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.MetaOverrides
import com.tsf.music.core.database.MetaOverridesCodec
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.database.OkHttpDownloadHttp
import com.tsf.music.core.database.StoreKeys
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.BanditStore
import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.MindbeatKillSwitch
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.ShuffleOptions
import com.tsf.music.core.mindbeat.ShuffleRetreat
import com.tsf.music.core.mindbeat.SurfaceCtx
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.buildRadioV2
import com.tsf.music.core.mindbeat.buildShuffleRecs
import com.tsf.music.core.mindbeat.deferProfileRebuild
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.legacyRadio
import com.tsf.music.core.mindbeat.loadProfileSnapshot
import com.tsf.music.core.mindbeat.resetProfile
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.CipherCacheDeps
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.NetworkState
import com.tsf.music.core.network.YtPoTokenBridge
import com.tsf.music.core.network.networkStateProvider
import com.tsf.music.core.network.refreshNetworkKind
import com.tsf.music.feature.core.library.MemoryTagsService
import com.tsf.music.feature.core.player.BookmarkService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real Android KV backend — SharedPreferences, not a test double. */
class AndroidKeyValueStore(context: Context) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences("tsf.store.v1", Context.MODE_PRIVATE)
    @Synchronized override fun get(key: String): String? = prefs.getString(key, null)
    @Synchronized override fun set(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    @Synchronized override fun remove(key: String) { prefs.edit().remove(key).apply() }
}

/** YT cipher cache persisted through the shared app KV file (A24 RAM→KV→fetch order). */
private class AppCipherCacheDeps(private val kv: KeyValueStore) : CipherCacheDeps {
    override suspend fun getRaw(key: String): String? = kv.get(key)
    override suspend fun setRaw(key: String, value: String) = kv.set(key, value)
    override fun now(): Long = System.currentTimeMillis()
}

/** Volatile kill-switch flag shared by the non-suspend seams (search/bridge). */
class BrainFlag {
    @Volatile var disabled: Boolean = false
}

/**
 * Single shared foreground/background source. `OwnershipCore` gives the
 * foreground provider transitions only while `"active"`, and the headless
 * service transitions otherwise; both read this one state.
 */
class AppStateSource {
    private val ref = AtomicReference("background")
    val current: String get() = ref.get()
    fun set(state: String) { ref.set(state) }
}

/** The real audio stack over the Media3 engine + ledger bridge. */
class AudioGraph(
    val engine: Media3AudioEngine,
    val bridge: EventLedgerPlayerBridge,
    val controller: PlayerControllerCore,
    val serviceCore: PlaybackServiceCore,
    val queueSaver: DebouncedQueueSaver,
)

/**
 * The single app-owned production graph (Wave 7 / issues #24 + #9).
 *
 * It installs the real Android SQLite driver, creates the real store/content/
 * download facades, the real MINDBEAT ledger (events, listens, KV through the
 * fixed typed codec), the stateful bandit, the session brain, the trust
 * profile snapshot, the real search engine deps, the Media3 audio engine with
 * its ledger bridge, the foreground-capable playback service core and the
 * hidden PO-token WebView host — nothing in here is a mock, and no shipped
 * path swaps in an in-memory backend.
 */
object TsfContainer {

    class Runtime(
        val appContext: Context,
        val store: TsfStore,
        val content: ContentStore,
        val downloads: DownloadManager,
        val kv: KeyValueStore,
        val contentDb: AppContentDb,
        val ledgerStore: SqliteLedgerStore,
        val ledger: EventLedger,
        val bandit: BanditStore,
        val killSwitch: MindbeatKillSwitch,
        val brainFlag: BrainFlag,
        val session: SessionBrain,
        val profile: MutableStateFlow<TasteProfile>,
        val catalog: AppCatalogApi,
        val searchDeps: AppSearchDeps,
        val audio: AudioGraph,
        val playback: AppPlaybackEnv,
        val memoryService: MemoryTagsService,
        val bookmarks: BookmarkService,
        val paletteSource: AppPaletteSource,
        val imageLoader: AppImageLoader,
        val aiImageLoader: AppAiImageLoader,
        val genreImageLoader: AppGenreImageLoader,
        val homeSource: AppHomeSource,
        val searchSource: AppSearchSource,
        val librarySource: AppLibrarySource,
        val crateSource: AppCrateSource,
        val scope: CoroutineScope,
        val appStateSource: AppStateSource,
    ) {
        var brainDisabled: Boolean
            get() = brainFlag.disabled
            set(value) { brainFlag.disabled = value }

        /** Shared foreground lifecycle state consumed by controller + service. */
        val appState: String get() = appStateSource.current
        fun setAppState(state: String) = appStateSource.set(state)

        /** The retained Media3 connection to [TsfPlaybackService] (#75). */
        val playbackService: PlaybackServiceConnection = PlaybackServiceConnection(appContext)

        fun now(): Long = System.currentTimeMillis()

        /** Session push keeps the brain warm whenever a listen finalizes. */
        fun pushListen(listen: ListenRecord) {
            session.push(listen)
        }

        fun currentProfile(): TasteProfile = profile.value

        /** Fresh surface context for every recommendation surface call. */
        fun surfaceCtx(
            listens: List<ListenRecord> = emptyList(),
        ): SurfaceCtx = SurfaceCtx(
            api = catalog,
            profile = profile.value,
            session = session.state,
            now = now(),
            listens = listens,
            banditArms = bandit.snapshot(),
            onExposure = { trackId, surface, rank, exploration ->
                recordExposure(trackId, surface, rank, exploration)
            },
            disabled = brainFlag.disabled,
        )

        /** Surface context over the ledger's last 7 days (radio/shuffle dedup). */
        suspend fun surfaceCtx7d(): SurfaceCtx = surfaceCtx(listens = ledger.getListens(7))

        private val recSkipStrikes = AtomicInteger(0)

        /**
         * TS parity (`recSkipStrikes`): consecutive early-skipped recommended
         * listens arm the 2-strike retreat; any other recommended outcome
         * (e.g. completed) resets the counter.
         */
        fun trackShuffleOutcome(record: ListenRecord) {
            if (!record.wasRecommended) return
            val bad = record.grade == ListenGrade.INSTANT_REJECT ||
                record.grade == ListenGrade.EARLY_SKIP ||
                record.grade == ListenGrade.MID_SKIP
            if (bad) recSkipStrikes.incrementAndGet() else recSkipStrikes.set(0)
        }

        fun shuffleRetreatActive(): Boolean =
            recSkipStrikes.get() >= ShuffleRetreat.STRIKE_THRESHOLD

        /**
         * Shared production Smart Shuffle seam used by both the playback
         * bridge (primary) and controller fallback. Carries the 7-day ledger
         * window, queue-healing target and 2-strike retreat state.
         */
        suspend fun shuffleRecs(
            upcoming: List<Track>,
            healFrom: Track? = null,
        ): List<Track> = buildShuffleRecs(
            surfaceCtx7d(),
            upcoming,
            ShuffleOptions(healFrom = healFrom, retreat = shuffleRetreatActive()),
        )

        /**
         * REC_EXPOSURE is a fire-and-forget ledger write from the synchronous
         * surface callback. Scope it to the runtime and let the ledger's write
         * chain serialize the append.
         */
        private fun recordExposure(
            trackId: String,
            surface: SourceSurface,
            rank: Int,
            exploration: Boolean,
        ) {
            scope.launch {
                try {
                    ledger.recExposed(trackId, surface, rank, exploration)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("container.recExposure", t)
                }
            }
        }

        private val warmLock = Mutex()
        private val warmed = AtomicBoolean(false)
        private val profileRebuildMutex = Mutex()

        /**
         * Corrections mutations share the rebuild lock so an in-flight
         * deferred rebuild can never publish a stale Corrections snapshot
         * over a just-persisted mute/boost/block.
         */
        internal suspend fun <T> withProfileWrite(block: suspend () -> T): T =
            profileRebuildMutex.withLock { block() }

        /**
         * Serialized deferred rebuild: every trigger (boot, finalized listen)
         * re-reads the ledger at execution time, persists the snapshot and
         * publishes it, so an older rebuild can never overwrite a newer one.
         */
        fun scheduleProfileRebuild() {
            scope.launch {
                try {
                    profileRebuildMutex.withLock {
                        deferProfileRebuild(ledgerStore, scope, now()) { rebuilt ->
                            profile.value = rebuilt
                        }.join()
                    }
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("container.profileRebuild", t)
                }
            }
        }

        /**
         * Idempotent boot: ledger recovery + compaction, kill-switch hydrate,
         * bandit hydrate, profile snapshot restore, deferred full rebuild and
         * the forced network-kind refresh (A47).
         */
        suspend fun warmUp() = warmLock.withLock {
            if (!warmed.get()) {
                ledger.init()
                brainDisabled = killSwitch.hydrate()
                bandit.hydrate()
                profile.value = loadProfileSnapshot(ledgerStore, now())
                warmed.set(true)
            }
            refreshNetworkKind(force = true)
            // Full rebuild runs off the boot path and persists the new snapshot.
            scheduleProfileRebuild()
        }

        private val bootMutex = Mutex()
        private var controllerBooted = false

        /** A47 — real boot: warm the graph, connect the playback service and restore the queue. */
        suspend fun refreshAtBoot() {
            warmUp()
            bootMutex.withLock {
                if (controllerBooted) return
                connectPlaybackService()
                try {
                    audio.controller.boot()
                    controllerBooted = true
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("container.controllerBoot", t)
                }
            }
        }

        private suspend fun connectPlaybackService() {
            kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                playbackService.connect()
            }
        }

        /** Trust data control: toggle the persisted intelligence kill switch. */
        suspend fun setIntelligenceEnabled(enabled: Boolean) {
            killSwitch.setDisabled(!enabled)
            brainDisabled = !enabled
        }

        /**
         * Trust reset: wipe the model, cached surfaces and SessionBrain, and
         * clear both onboarding-done markers + stored name so onboarding runs
         * again (TS `resetProfile` + `kvSet('onboardingDone', false)`).
         */
        suspend fun resetProfileAndOnboarding() {
            val stamp = now()
            val fresh = withProfileWrite {
                resetProfile(
                    store = ledgerStore,
                    now = stamp,
                    clearCaches = {
                        store.clearCaches()
                        homeSource.clearCaches()
                    },
                    resetSession = { session.reset(stamp) },
                )
            }
            profile.value = fresh
            kv.remove(ONBOARDING_DONE_KEY)
            kv.remove(USER_NAME_KEY)
            ledgerStore.setKV<String?>(ONBOARDING_DONE_LEDGER_KEY, null)
        }
    }

    @Volatile private var instance: Runtime? = null
    @Volatile private var poBridge: YtPoTokenBridge? = null

    @Synchronized
    fun init(context: Context): Runtime {
        instance?.let { return it } // idempotent: never leak a second DB graph
        AndroidSqliteDriver.install()
        val app = context.applicationContext
        val kv = AndroidKeyValueStore(app)
        val store = TsfStore(kv)
        // E4/E10: hydrate the metadata-override display lens from tsf.metaOverrides.v1
        // before the playback env subscribes to it.
        MetaOverrides.init { MetaOverridesCodec.decode(kv.get(StoreKeys.META_OVERRIDES)) }
        val contentDb = AppContentDb(File(app.filesDir, "appcontent.db").absolutePath)
        val content = ContentStoreImpl(contentDb)
        val downloads = DownloadManager(app.filesDir.absolutePath, store, OkHttpDownloadHttp())

        // ── MINDBEAT ledger (the issue-#64-fixed KV codec ships here) ──────
        val mindbeatDb = MindbeatDb(File(app.filesDir, "mindbeat.db").absolutePath)
        val ledgerStore = SqliteLedgerStore(mindbeatDb)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ledger = EventLedger(
            store = ledgerStore,
            onFailure = { stage, t -> DatabaseRuntime.degraded("ledger.$stage", t) },
        )
        val bandit = BanditStore(SqliteBanditKV(mindbeatDb))
        val brainFlag = BrainFlag()
        val killSwitch = MindbeatKillSwitch(
            store = ledgerStore,
            onDisabled = { scope.launch { bandit.cancelPendingWrites() } },
        )
        val session = SessionBrain(System.currentTimeMillis())
        val profile = MutableStateFlow(emptyProfile(System.currentTimeMillis()))

        // ── Network seams: real connectivity + cipher cache + data saver ──
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        networkStateProvider = {
            val active = manager.activeNetwork
            val caps = active?.let { manager.getNetworkCapabilities(it) }
            val type = when {
                caps == null -> "NONE"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                else -> "UNKNOWN"
            }
            NetworkState(type)
        }
        NetworkRuntime.dataSaverActive = store.getDataSaver()
        NetworkRuntime.cipherCacheDeps = AppCipherCacheDeps(kv)

        // ── Real audio stack: Media3 engine + ledger bridge + controller ──
        val catalog = AppCatalogApi()
        val appStateSource = AppStateSource()
        lateinit var runtime: Runtime
        val bridge = EventLedgerPlayerBridge(
            ledger = ledger,
            radioProvider = { seed, count -> buildRadioV2(runtime.surfaceCtx7d(), seed, count) },
            legacyRadioProvider = { seed, count -> legacyRadio(catalog, seed, count) },
            shuffleProvider = { upcoming, healFrom -> runtime.shuffleRecs(upcoming, healFrom) },
            onListenFinalized = { record ->
                runtime.pushListen(record)
                runtime.trackShuffleOutcome(record)
                bandit.observe(record)
                bandit.scheduleFlushAsync()
                runtime.scheduleProfileRebuild()
            },
        )
        val engine = Media3AudioEngine(
            context = app,
            crossfadeSecondsProvider = { store.getCrossfadeSeconds() },
        )
        val queueSaver = createAndroidQueueSaver(kv, scope)
        val controller = PlayerControllerCore(
            engine = engine,
            deps = ControllerDeps(
                store = store,
                bridge = bridge,
                loadPersistedQueue = { restorePersistedQueue(kv) },
                getDownloadIndex = { store.getDownloadIndex() },
                onQueueChanged = { queue, activeId -> queueSaver.save(queue, activeId) },
                recommendations = { upcoming, _ -> runtime.shuffleRecs(upcoming) },
                perfMark = { event -> PerfMark.event(event) },
            ),
            scope = scope,
        )
        val serviceCore = PlaybackServiceCore(
            engine = engine,
            deps = ServiceDeps(
                store = store,
                bridge = bridge,
                appState = { appStateSource.current },
            ),
        )
        val audio = AudioGraph(engine, bridge, controller, serviceCore, queueSaver)

        // ── Search engine deps over the real ledger + store + profile ────
        val searchDeps = AppSearchDeps(store, ledger, ledgerStore, profile, session, brainFlag)

        val playback = AppPlaybackEnv(
            appContext = app,
            store = store,
            kv = kv,
            content = content,
            downloads = downloads,
            brainFlag = brainFlag,
            killSwitch = killSwitch,
            audio = audio,
            profile = profile,
            session = session,
            catalog = catalog,
        )
        lateinit var runtimeRef: TsfContainer.Runtime
        val homeSource = AppHomeSource(
            store = store,
            catalog = catalog,
            profile = profile,
            session = session,
            brainFlag = brainFlag,
            kv = kv,
            surfaceCtx = { days ->
                runtimeRef.surfaceCtx(listens = runtimeRef.ledger.getListens(days))
            },
        )
        val searchSource = AppSearchSource(store, searchDeps, catalog, session, brainFlag)
        val librarySource = AppLibrarySource(store, ledger)
        val crateSource = AppCrateSource(store, downloads, ledger)
        val memoryService = MemoryTagsService(AppMemoryTagsStore(content))
        val bookmarksService = BookmarkService(AppBookmarksStore(content, kv))
        val paletteSource = AppPaletteSource(AppArtworkDecoder())
        val imageLoader = AppImageLoader()
        val aiImageLoader = AppAiImageLoader()
        val genreImageLoader = AppGenreImageLoader()

        runtimeRef = Runtime(
            appContext = app,
            store = store,
            content = content,
            downloads = downloads,
            kv = kv,
            contentDb = contentDb,
            ledgerStore = ledgerStore,
            ledger = ledger,
            bandit = bandit,
            killSwitch = killSwitch,
            brainFlag = brainFlag,
            session = session,
            profile = profile,
            catalog = catalog,
            searchDeps = searchDeps,
            audio = audio,
            playback = playback,
            memoryService = memoryService,
            bookmarks = bookmarksService,
            paletteSource = paletteSource,
            imageLoader = imageLoader,
            aiImageLoader = aiImageLoader,
            genreImageLoader = genreImageLoader,
            homeSource = homeSource,
            searchSource = searchSource,
            librarySource = librarySource,
            crateSource = crateSource,
            scope = scope,
            appStateSource = appStateSource,
        )
        runtime = runtimeRef
        searchSource.bind(runtimeRef)
        crateSource.bind(runtimeRef)
        playback.bind(runtimeRef)

        // #74 — engine active-track transitions feed the single owner in order.
        val activeTransitions = Channel<Track?>(Channel.UNLIMITED)
        engine.onActiveTrackChanged = { track -> activeTransitions.trySend(track) }
        scope.launch {
            for (track in activeTransitions) {
                if (track == null || track.id.isEmpty()) continue
                try {
                    controller.handleActiveTrackChange(track, appStateSource.current)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("container.activeTrack", t)
                }
            }
        }

        // A33: hidden PO-token WebView host + bridge installed at app boot
        // (main thread only — WebView creation is a UI-thread operation).
        if (Looper.myLooper() == Looper.getMainLooper()) {
            installPoHost(app)
        }

        instance = runtimeRef
        return runtimeRef
    }

    private fun installPoHost(app: Context) {
        if (poBridge != null) return
        val host = HiddenPoWebViewHost(app)
        val bridge = YtPoTokenBridge(host)
        bridge.install()
        poBridge = bridge
    }

    fun get(): Runtime = instance ?: error("TsfContainer.init() must be called first")

    /** Test/lifecycle seam: detach the process-wide singletons (never in prod flow). */
    internal fun resetForTests() {
        instance?.playbackService?.release()
        instance?.scope?.cancel()
        poBridge?.uninstall()
        poBridge = null
        instance = null
        MetaOverrides.resetForTests()
    }
}
