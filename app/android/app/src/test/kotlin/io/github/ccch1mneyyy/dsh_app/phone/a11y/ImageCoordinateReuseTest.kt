package io.github.ccch1mneyyy.dsh_app.phone.a11y

import org.junit.Assert.*
import org.junit.Test

class ImageCoordinateReuseTest {
    private val frame = VisualFrame.capture(8, 8) { _, row -> row.fill(0xff808080.toInt()) }
    private val cropped = ImageGeometry(20, 80, 0.5f, 0.5f, 240, 400)
    private val display = ImageGeometry(0, 0, 1f, 1f, 600, 1000)
    private fun image(time: Long, geometry: ImageGeometry = cropped) = ImageObservation(geometry, time, frame)

    @Test fun aVerificationDisplayCaptureKeepsTheOriginalCroppedPixelMapping() {
        val original = image(1_000)
        val current = image(2_000, display)
        assertFalse(original.sameViewportAs(current, 2_000))
        assertEquals(220 to 280, original.reusablePoint(current, 100, 100, 2_000))
        assertNotEquals(current.geometry.toScreen(100, 100), original.reusablePoint(current, 100, 100, 2_000))
    }

    @Test fun coordinatesRemainAvailablePastThirtySecondsAndThroughNinetySeconds() {
        val original = image(1_000)
        for (age in listOf(30_001L, 89_999L, 90_000L)) {
            val now = 1_000 + age
            assertEquals(220 to 280, original.reusablePoint(image(now, display), 100, 100, now))
        }
        assertNull(original.reusablePoint(image(91_001, display), 100, 100, 91_001))
    }

    @Test fun futureFramesOlderVerificationAndOutOfImagePointsNeverAuthorizeCoordinates() {
        val original = image(1_000)
        assertNull(original.reusablePoint(image(2_001), 100, 100, 2_000))
        assertNull(original.reusablePoint(image(999), 100, 100, 2_000))
        assertNull(original.reusablePoint(image(2_000), -1, 100, 2_000))
        assertNull(original.reusablePoint(image(2_000), 240, 100, 2_000))
        assertNull(original.reusablePoint(image(2_000), 100, 400, 2_000))
    }
}
