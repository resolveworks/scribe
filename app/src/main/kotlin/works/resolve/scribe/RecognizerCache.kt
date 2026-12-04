package works.resolve.scribe

/** Single warm model. Only accessed by the dictation worker, with no live stream. */
internal class RecognizerCache<T : Any>(private val release: (T) -> Unit) {
    private var loaded: Pair<SpeechModel, T>? = null

    fun getOrLoad(model: SpeechModel, load: () -> T): T {
        val previous = loaded
        if (previous?.first == model) return previous.second

        // Drop the old model first to avoid holding two native models in memory.
        loaded = null
        if (previous != null) release(previous.second)
        return load().also { loaded = model to it }
    }
}
