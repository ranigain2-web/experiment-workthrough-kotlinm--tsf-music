package com.tsf.music.core.database

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

/** E9 — full TS downloads.ts lifecycle: status-200 gate, resume, index-on-success. */
class DownloadManagerTest {
    @TempDir lateinit var dir: Path

    private class MemoryKv : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        @Synchronized override fun get(key: String) = map[key]
        @Synchronized override fun set(key: String, value: String) { map[key] = value }
        @Synchronized override fun remove(key: String) { map.remove(key) }
    }

    private fun track(id: String) = Track(
        id = id, title = id, artist = "a", artwork = "", duration = 100.0,
        source = TrackSource.SAAVN, streamUrl = "https://unused.example/$id",
    )

    private fun newStore() = TsfStore(MemoryKv(), now = { 1_000L })

    @AfterEach
    fun tearDown() { DatabaseRuntime.resetForTests() }

    @Test
    @DisplayName("E9: status 200 writes the file, reports progress, and upserts index ONLY on success")
    fun e9SuccessUpdatesIndex() {
        val store = newStore()
        val seen = ArrayList<Float>()
        val http = DownloadHttp { _, target, progress ->
            File(target).writeBytes(byteArrayOf(1, 2, 3, 4))
            progress(0.5f); progress(1.0f)
            200
        }
        val mgr = DownloadManager(dir.toString(), store, http)
        val t = track("song?1") // unsafe id must be sanitized in the path
        assertTrue(mgr.downloadTrack(t, seen::add))
        assertEquals(listOf(0.5f, 1.0f), seen)
        assertTrue(File(Downloads.localPathFor(dir.toString(), t.id)).exists())
        val indexed = store.getDownloadIndex().single()
        assertEquals(t.id, indexed.id)
        assertEquals(Downloads.localPathFor(dir.toString(), t.id), indexed.localUri)
        assertTrue(mgr.verifyDownloads().isNotEmpty())
    }

    @Test
    @DisplayName("E9: non-200 deletes the partial file and leaves the index untouched")
    fun e9Non200DeletesPartial() {
        val store = newStore()
        store.setDownloadIndex(listOf(track("keep").copy(localUri = "somewhere")))
        val http = DownloadHttp { _, target, _ -> File(target).writeBytes(byteArrayOf(9)); 404 }
        val stages = ArrayList<String>()
        DatabaseRuntime.onDegraded = { stage, _ -> stages.add(stage) }
        val mgr = DownloadManager(dir.toString(), store, http)
        assertFalse(mgr.downloadTrack(track("bad")))
        assertFalse(File(Downloads.localPathFor(dir.toString(), "bad")).exists())
        assertEquals(listOf("keep"), store.getDownloadIndex().map { it.id })
        assertTrue("downloads.status" in stages, "HTTP failure must be reported (G8)")
    }

    @Test
    @DisplayName("E9: 2xx-non-200 (204) is rejected, deletes target, leaves index untouched and reports status")
    fun e9Strict200Rejects204() {
        val store = newStore()
        store.setDownloadIndex(listOf(track("keep").copy(localUri = "somewhere")))
        val stages = ArrayList<String>()
        DatabaseRuntime.onDegraded = { stage, _ -> stages.add(stage) }
        val http = DownloadHttp { _, _, _ -> 204 }
        val mgr = DownloadManager(dir.toString(), store, http)
        assertFalse(mgr.downloadTrack(track("nocontent")))
        assertFalse(File(Downloads.localPathFor(dir.toString(), "nocontent")).exists())
        assertEquals(listOf("keep"), store.getDownloadIndex().map { it.id })
        assertTrue("downloads.status" in stages, "strict status rejection must be observable (G8)")
    }

    @Test
    @DisplayName("E9: 204 during resume deletes the stale partial file and never indexes it")
    fun e9Strict200Rejects204OnResume() {
        val store = newStore()
        val target = File(Downloads.localPathFor(dir.toString(), "stale"))
        target.parentFile?.mkdirs()
        target.writeBytes(byteArrayOf(1, 2, 3))
        val stages = ArrayList<String>()
        DatabaseRuntime.onDegraded = { stage, _ -> stages.add(stage) }
        val http = DownloadHttp { _, path, _ ->
            // A misbehaving resume that writes a few more bytes then reports 204.
            File(path).appendBytes(byteArrayOf(4))
            204
        }
        val mgr = DownloadManager(dir.toString(), store, http)
        assertFalse(mgr.downloadTrack(track("stale")))
        assertFalse(target.exists(), "stale partial must be removed on rejected 2xx")
        assertTrue(store.getDownloadIndex().isEmpty())
        assertTrue("downloads.status" in stages)
    }

    @Test
    @DisplayName("E9: 200 response that lands no bytes is rejected (no missing-file index row)")
    fun e9Strict200RequiresBytes() {
        val store = newStore()
        val stages = ArrayList<String>()
        DatabaseRuntime.onDegraded = { stage, _ -> stages.add(stage) }
        val mgr = DownloadManager(dir.toString(), store, DownloadHttp { _, _, _ -> 200 })
        assertFalse(mgr.downloadTrack(track("empty")))
        assertFalse(File(Downloads.localPathFor(dir.toString(), "empty")).exists())
        assertTrue(store.getDownloadIndex().isEmpty())
        assertTrue("downloads.status" in stages)
    }

    @Test
    @DisplayName("E9: 206 without a prior partial is rejected; genuine 206 append succeeds and indexes")
    fun e9Resume206Gate() {
        val store = newStore()
        // 206 on a fresh target is not a genuine resume.
        val bogus = DownloadHttp { _, path, _ ->
            File(path).writeBytes(byteArrayOf(1, 2))
            206
        }
        val mgrBogus = DownloadManager(dir.toString(), store, bogus)
        assertFalse(mgrBogus.downloadTrack(track("bogus206")))
        assertFalse(File(Downloads.localPathFor(dir.toString(), "bogus206")).exists())
        assertTrue(store.getDownloadIndex().isEmpty())

        // Genuine resume: existing partial grows via 206 append, index updated.
        val target = File(Downloads.localPathFor(dir.toString(), "resume"))
        target.parentFile?.mkdirs()
        target.writeBytes("abc".toByteArray())
        val stages = ArrayList<String>()
        DatabaseRuntime.onDegraded = { stage, _ -> stages.add(stage) }
        val append = DownloadHttp { _, path, progress ->
            File(path).appendBytes("def".toByteArray())
            progress(1f)
            206
        }
        val mgr = DownloadManager(dir.toString(), store, append)
        assertTrue(mgr.downloadTrack(track("resume")))
        assertEquals("abcdef", target.readText())
        assertEquals(listOf("resume"), store.getDownloadIndex().map { it.id })
        assertTrue(stages.isEmpty())
    }

    @Test
    @DisplayName("E9: transport exception deletes the partial file, index untouched, failure observable")
    fun e9ExceptionDeletesPartial() {
        val store = newStore()
        val http = DownloadHttp { _, target, _ ->
            File(target).writeBytes(byteArrayOf(9))
            throw IllegalStateException("socket died")
        }
        val stages = ArrayList<String>()
        DatabaseRuntime.onDegraded = { stage, _ -> stages.add(stage) }
        val mgr = DownloadManager(dir.toString(), store, http)
        assertFalse(mgr.downloadTrack(track("boom")))
        assertFalse(File(Downloads.localPathFor(dir.toString(), "boom")).exists())
        assertTrue(store.getDownloadIndex().isEmpty())
        assertTrue("downloads.io" in stages)
    }

    @Test
    @DisplayName("E9: deleteDownload removes file + row idempotently; verifyDownloads persists pruning")
    fun e9DeleteAndPrune() {
        val store = newStore()
        val http = DownloadHttp { _, target, _ -> File(target).writeBytes(byteArrayOf(7)); 200 }
        val mgr = DownloadManager(dir.toString(), store, http)
        val a = track("a")
        val b = track("b")
        assertTrue(mgr.downloadTrack(a))
        assertTrue(mgr.downloadTrack(b))
        assertEquals(2, store.getDownloadIndex().size)

        mgr.deleteDownload(a)
        assertFalse(File(Downloads.localPathFor(dir.toString(), "a")).exists())
        assertEquals(listOf("b"), store.getDownloadIndex().map { it.id })
        mgr.deleteDownload(a) // idempotent

        // Remove b's file behind the manager's back: verify must prune + persist.
        File(Downloads.localPathFor(dir.toString(), "b")).delete()
        assertTrue(mgr.verifyDownloads().isEmpty())
        assertTrue(store.getDownloadIndex().isEmpty())
    }

    @Test
    @DisplayName("E9: no stream URL is an honest no-op (no file, no index row)")
    fun e9NoStreamUrl() {
        val store = newStore()
        val mgr = DownloadManager(dir.toString(), store, DownloadHttp { _, _, _ -> 200 }) { null }
        assertFalse(mgr.downloadTrack(track("none")))
        assertTrue(store.getDownloadIndex().isEmpty())
    }

    @Test
    @DisplayName("E9: real OkHttp 200 restart resets progress to zero and stays monotonic (#66)")
    fun e9RealHttp200RestartProgressStartsNearZero() {
        val body = ByteArray(65_536) { (it % 251).toByte() }
        val server = HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/song") { exchange ->
            // Ignore Range: respond 200 with the full body (restart).
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/song"
        try {
            val target = File(dir.toString(), Downloads.DIR_NAME).also { it.mkdirs() }
                .resolve("restart${Downloads.EXT}")
            target.writeBytes(ByteArray(32_768) { 7 }) // stale partial file
            val progress = ArrayList<Float>()
            val http = OkHttpDownloadHttp()
            assertEquals(200, http.downloadTo(url, target.path, progress::add))
            assertTrue(target.readBytes().contentEquals(body), "downloaded body must replace stale partial")
            assertTrue(progress.isNotEmpty(), "progress must be reported: $progress")
            assertTrue(progress.first() <= 0.30f, "first progress must count from zero, got ${progress.first()}")
            assertTrue(progress.all { it in 0f..1f }, "progress must stay within [0,1]: $progress")
            assertTrue(progress.zipWithNext().all { (a, b) -> b >= a }, "progress must be monotonic: $progress")
            assertEquals(1.0f, progress.last(), 0.0001f)
        } finally {
            server.stop(0)
        }
    }

    @Test
    @DisplayName("E9: unknown-length restart never reports a ratio against the stale partial (#66)")
    fun e9RealHttpUnknownLengthSkipsProgressRatio() {
        val body = ByteArray(40_000) { (it % 113).toByte() }
        val server = HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/chunked") { exchange ->
            exchange.sendResponseHeaders(200, 0) // chunked, Content-Length unknown
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/chunked"
        try {
            val target = File(dir.toString(), Downloads.DIR_NAME).also { it.mkdirs() }
                .resolve("chunked${Downloads.EXT}")
            target.writeBytes(ByteArray(32_768) { 5 })
            val progress = ArrayList<Float>()
            val http = OkHttpDownloadHttp()
            assertEquals(200, http.downloadTo(url, target.path, progress::add))
            assertTrue(target.readBytes().contentEquals(body), "downloaded body must replace stale partial")
            assertTrue(progress.isEmpty(), "unknown total must never claim a stale ratio: $progress")
        } finally {
            server.stop(0)
        }
    }

    @Test
    @DisplayName("E9: real OkHttp downloader resumes with Range (206 append) and restarts on 200")
    fun e9RealHttpResume() {
        // JDK's real HTTP server: no mock library, genuine range/status behaviour.
        val server = HttpServer.create(java.net.InetSocketAddress(0), 0)
        val seenRanges = ArrayList<String?>()
        server.createContext("/song") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            seenRanges.add(range)
            val bytes = if (range == "bytes=3-") "def".toByteArray() else "XYZ".toByteArray()
            val status = if (range == "bytes=3-") 206 else 200
            if (status == 206) exchange.responseHeaders.set("Content-Range", "bytes 3-5/6")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/song"
        try {
            val target = File(dir.toString(), Downloads.DIR_NAME).also { it.mkdirs() }
                .resolve("resume${Downloads.EXT}")
            target.writeBytes("abc".toByteArray()) // partial file (3 bytes)
            val http = OkHttpDownloadHttp()
            assertEquals(206, http.downloadTo(url, target.path) {})
            assertEquals("abcdef", target.readText()) // appended at offset 3
            assertEquals("bytes=3-", seenRanges.last())

            // A 200 (no Range honored) restarts from scratch rather than appending.
            seenRanges.clear()
            assertEquals(200, http.downloadTo(url, target.path) {})
            assertEquals("XYZ", target.readText())
        } finally {
            server.stop(0)
        }
    }
}
