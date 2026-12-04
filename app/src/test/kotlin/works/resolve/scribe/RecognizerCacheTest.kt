package works.resolve.scribe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RecognizerCacheTest {
    private val first = model("first")
    private val second = model("second")

    @Test
    fun sameModelReusesTheLoadedRecognizer() {
        val recognizer = Any()
        val cache = RecognizerCache<Any> { error("Still in use") }
        assertSame(recognizer, cache.getOrLoad(first) { recognizer })
        assertSame(recognizer, cache.getOrLoad(first) { error("Already warm") })
    }

    @Test
    fun switchingModelsReleasesTheOldRecognizerBeforeLoading() {
        val previous = Any()
        val next = Any()
        val released = mutableListOf<Any>()
        val cache = RecognizerCache<Any> { released.add(it) }
        cache.getOrLoad(first) { previous }
        assertSame(
            next,
            cache.getOrLoad(second) {
                assertEquals(listOf(previous), released)
                next
            }
        )
        assertSame(next, cache.getOrLoad(second) { error("Already warm") })
        assertEquals(listOf(previous), released)
    }

    @Test
    fun failedReplacementDoesNotReuseOrReleaseTheOldRecognizerAgain() {
        val previous = Any()
        val reloaded = Any()
        val released = mutableListOf<Any>()
        val cache = RecognizerCache<Any> { released.add(it) }
        cache.getOrLoad(first) { previous }
        assertThrows(IllegalStateException::class.java) {
            cache.getOrLoad(second) { error("Load failed") }
        }
        assertSame(reloaded, cache.getOrLoad(first) { reloaded })
        assertEquals(listOf(previous), released)
    }

    private fun model(id: String) = SpeechModel(id, emptyList()) {
        error("No native model in this test")
    }
}
