package works.resolve.scribe.ime

import kotlin.math.pow
import kotlin.math.sqrt

//
// Pure math for the mic-volume visualization. Kept free of Android object
// graphs so it is trivially unit-testable; the capture side feeds it raw
// float PCM chunks and the UI gets a smooth 0..1 loudness value.
//

/**
 * Maps raw mic PCM to a 0..1 "how loud is it right now" value.
 *
 * Raw RMS spans roughly 0.001..0.3 over normal speech, but a circle that
 * only reacts to shouts is useless. The perceptual curve
 * `1 - 0.1^(24 * rms)` compresses that dynamic range — the exponent makes
 * the mapping grow steeply at first — so ordinary speech reads visibly on
 * the pulsing circle while clipping still saturates near 1. Same approach
 * as FUTO's voice input.
 */
internal object AudioLevels {

    /** Root-mean-square of normalized float PCM. Empty input yields 0f. */
    internal fun rms(samples: FloatArray): Float = if (samples.isEmpty()) {
        0f
    } else {
        sqrt(samples.sumOf { it.toDouble() * it } / samples.size).toFloat()
    }

    /** Perceptual loudness mapping `1 - 0.1^(24 * rms)`, clamped to 0f..1f. */
    internal fun magnitudeOf(rms: Float): Float = (1f - 0.1f.pow(24f * rms)).coerceIn(0f, 1f)
}
