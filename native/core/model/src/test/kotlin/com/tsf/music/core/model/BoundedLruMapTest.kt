package com.tsf.music.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class BoundedLruMapTest {
    @DisplayName("G7: BoundedLruMap evicts the oldest at cap (LRU-30)")
    @Test
    fun evictsOldest() {
        val m = BoundedLruMap<String, Int>(30)
        for (i in 0 until 31) m.set("k$i", i)
        assertEquals(30, m.size)
        assertFalse(m.has("k0"))
        assertTrue(m.has("k30"))
        assertNull(m.get("k0"))
    }

    @DisplayName("G7: get() refreshes recency (true LRU, not FIFO)")
    @Test
    fun getRefreshesRecency() {
        val m = BoundedLruMap<String, Int>(3)
        m.set("a", 1)
        m.set("b", 2)
        m.set("c", 3)
        assertEquals(1, m.get("a")) // a is hot now
        m.set("d", 4) // b (coldest) goes — NOT a
        assertTrue(m.has("a"))
        assertFalse(m.has("b"))
        assertEquals(3, m.size)
        assertEquals(listOf("c", "a", "d"), listOf("c", "a", "d").filter { m.has(it) })
    }

    @DisplayName("G7: re-set of an existing key refreshes recency and updates value")
    @Test
    fun resetRefreshesRecency() {
        val m = BoundedLruMap<String, Int>(3)
        m.set("a", 1)
        m.set("b", 2)
        m.set("c", 3)
        m.set("a", 10)
        m.set("d", 4)
        assertTrue(m.has("a"))
        assertFalse(m.has("b"))
        assertEquals(10, m.get("a"))
        assertEquals(3, m.size)
    }

    @DisplayName("G7/P1 #36: concurrent get/set/delete never throws and respects the cap")
    @Test
    fun concurrentAccessNeverThrowsAndRespectsCap() {
        val m = BoundedLruMap<Int, Int>(64)
        val errors = Collections.synchronizedList(ArrayList<Throwable>())
        val start = CountDownLatch(1)
        val threads = (0 until 8).map { t ->
            thread {
                start.await()
                repeat(10_000) { i ->
                    try {
                        val key = (t * 7_919 + i) % 256
                        m.set(key, i)
                        m.get(key)
                        if (i % 13 == 0) m.delete(key)
                        if (i % 97 == 0) m.has(key)
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertTrue(errors.isEmpty(), "concurrent access threw: ${errors.take(3)}")
        assertTrue(m.size <= 64, "cap violated: ${m.size}")
    }

    @DisplayName("G7: cap below 1 is a construction error (no silent unbounded map)")
    @Test
    fun capValidation() {
        assertThrows(IllegalArgumentException::class.java) { BoundedLruMap<String, Int>(0) }
        assertThrows(IllegalArgumentException::class.java) { BoundedLruMap<String, Int>(-5) }
    }

    @DisplayName("G7: delete/clear/has/size semantics")
    @Test
    fun deleteClearHasSize() {
        val m = BoundedLruMap<String, String>(2)
        m.set("a", "1")
        m.set("b", "2")
        assertTrue(m.has("b"))
        assertEquals("2", m.get("b"))
        m.delete("b")
        assertFalse(m.has("b"))
        assertNull(m.get("b"))
        assertEquals(1, m.size)
        m.clear()
        assertEquals(0, m.size)
        assertEquals(0, m.size)
        // after delete, new insert fits within cap
        m.set("c", "3")
        m.set("d", "4")
        assertEquals(2, m.size)
        assertTrue(m.has("c") && m.has("d"))
    }

    @DisplayName("G7: nullable stored value still refreshes recency")
    @Test
    fun nullableValueRecency() {
        val m = BoundedLruMap<String, Int?>(3)
        m.set("a", null)
        m.set("b", 2)
        m.set("c", 3)
        assertNull(m.get("a")) // present null value refreshes
        m.set("d", 4)
        assertTrue(m.has("a"))
        assertFalse(m.has("b"))
    }
}
