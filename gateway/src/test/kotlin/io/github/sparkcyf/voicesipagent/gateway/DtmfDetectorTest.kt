package io.github.sparkcyf.voicesipagent.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class DtmfDetectorTest {
    private val rate = 8_000
    private val rows = mapOf('1' to 697, '2' to 697, '3' to 697, '4' to 770, '5' to 770, '6' to 770,
        '7' to 852, '8' to 852, '9' to 852, '*' to 941, '0' to 941, '#' to 941)
    private val cols = mapOf('1' to 1209, '2' to 1336, '3' to 1477, '4' to 1209, '5' to 1336, '6' to 1477,
        '7' to 1209, '8' to 1336, '9' to 1477, '*' to 1209, '0' to 1336, '#' to 1477)

    private fun tone(digit: Char, ms: Int, amp: Double = 6000.0, offset: Int = 0) = ShortArray(rate * ms / 1000) {
        val t = (it + offset).toDouble() / rate
        (amp * (sin(2 * PI * rows.getValue(digit) * t) + sin(2 * PI * cols.getValue(digit) * t)) / 2).toInt().toShort()
    }

    private fun silence(ms: Int) = ShortArray(rate * ms / 1000)

    private fun run(samples: ShortArray): List<Char> {
        val d = DtmfDetector(rate)
        val out = mutableListOf<Char>()
        samples.toList().chunked(160).forEach { f -> d.feed(f.toShortArray())?.let(out::add) }
        return out
    }

    @Test fun everyKeyIsRecognisedOnce() {
        for (digit in rows.keys) {
            assertEquals("digit $digit", listOf(digit), run(silence(100) + tone(digit, 120) + silence(100)))
        }
    }

    @Test fun twoPressesSeparatedBySilenceGiveTwoDigits() {
        assertEquals(listOf('1', '1'), run(tone('1', 100) + silence(80) + tone('1', 100) + silence(80)))
    }

    @Test fun veryShortBlipIsIgnored() {
        assertEquals(emptyList<Char>(), run(silence(50) + tone('5', 25) + silence(100)))
    }

    @Test fun quietLineNoiseIsIgnored() {
        val rnd = Random(1)
        val noise = ShortArray(rate) { (rnd.nextInt(-30, 30)).toShort() }
        assertEquals(emptyList<Char>(), run(noise))
    }

    @Test fun loudWhiteNoiseIsNotADigit() {
        val rnd = Random(2)
        val noise = ShortArray(rate * 2) { (rnd.nextInt(-8000, 8000)).toShort() }
        assertTrue(run(noise).isEmpty())
    }

    @Test fun singleToneLikeAWhistleIsNotADigit() {
        val whistle = ShortArray(rate) { (6000 * sin(2 * PI * 1000 * it / rate)).toInt().toShort() }
        assertTrue(run(whistle).isEmpty())
    }

    @Test fun digitSurvivesModerateNoise() {
        val rnd = Random(3)
        val noisy = tone('7', 150).map { (it + rnd.nextInt(-400, 400)).toShort() }.toShortArray()
        assertEquals(listOf('7'), run(silence(60) + noisy + silence(60)))
    }
}
