package com.parzival.binocucom.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadProtocolTest {
    @Test
    fun buildsWebsocketUrlFromHttpsAndHttp() {
        assertEquals("wss://your-pc.your-tailnet.ts.net/remote/ws", trackpadWsUrl("https://your-pc.your-tailnet.ts.net/"))
        assertEquals("ws://127.0.0.1:4545/remote/ws", trackpadWsUrl("http://127.0.0.1:4545"))
    }

    @Test
    fun accumulatorPreservesSubPixelRemainderAndScrollDirection() {
        val acc = TrackpadAccumulator()
        // Low sensitivity (0.5) remains calm and accumulates fractional dp moves cleanly.
        repeat(4) { acc.addMove(0.5f, 0.5f, 0.5f) }
        assertNull(acc.drainMove())
        acc.addMove(0.5f, 0.5f, 0.5f)
        assertEquals(1 to 1, acc.drainMove())

        // Tiny scroll stays near 5.5 units/dp; hard scroll accelerates smoothly.
        acc.addScroll(-1f, 2f)
        assertEquals(6 to 12, acc.drainScroll())

        acc.addScroll(0f, -24f)
        val hard = acc.drainScroll()!!
        assertEquals(0, hard.first)
        assertTrue(hard.second < -200)
    }

    @Test
    fun flingClampsLaunchAndDecaysToStop() {
        assertNull(ScrollFling.clampLaunchVelocity(80f, 80f))

        val clamped = ScrollFling.clampLaunchVelocity(0f, -5000f)
        assertNotNull(clamped)
        assertEquals(0f, clamped!!.first, 0.01f)
        assertEquals(-ScrollFling.MAX_LAUNCH_DP_PER_SEC, clamped.second, 0.01f)

        var vx = 0f
        var vy = -1000f
        var totalDy = 0f
        var steps = 0
        while (steps < 200) {
            val s = ScrollFling.step(vx, vy, 0.016f)
            totalDy += s.dyDp
            vx = s.nextVx
            vy = s.nextVy
            steps++
            if (s.done) break
        }
        assertTrue(steps in 20..180)
        assertTrue(totalDy < -180f)
    }

    @Test
    fun velocityTrackerResistsLiftOffJitterAndRejectsStalePauses() {
        val tracker = ScrollVelocityTracker()
        // Fast upward flick over ~75 ms followed by a tiny lift-off jitter frame.
        tracker.add(100L, 0f, -18f)
        tracker.add(116L, 0f, -22f)
        tracker.add(132L, 0f, -24f)
        tracker.add(148L, 0f, -20f)
        tracker.add(164L, 0f, -16f)
        tracker.add(175L, 0f, -0.5f)

        // Simulating straggler 2->1 finger lift 60 ms later: still well within stale window.
        val (vx, vy) = tracker.velocityDpPerSec(235L)
        assertEquals(0f, vx, 0.01f)
        assertTrue(vy < -1200f)
        assertNotNull(ScrollFling.clampLaunchVelocity(vx, vy))

        // Stopping and pausing 250 ms before lift kills residual momentum.
        val paused = tracker.velocityDpPerSec(425L)
        assertEquals(0f, paused.first, 0.01f)
        assertEquals(0f, paused.second, 0.01f)
    }

    @Test
    fun formatsCompactJsonFrames() {
        assertEquals("""{"t":"m","dx":5,"dy":-3}""", TrackpadFrames.move(5, -3))
        assertEquals("""{"t":"c","b":"right"}""", TrackpadFrames.click("right"))
        assertEquals("""{"t":"d","b":"left"}""", TrackpadFrames.down("left"))
        assertEquals("""{"t":"u","b":"left"}""", TrackpadFrames.up("left"))
        assertEquals("""{"t":"s","dx":0,"dy":-120}""", TrackpadFrames.scroll(0, -120))
        assertEquals("""{"t":"txt","s":"Hi \"PC\" \\ \u2713"}""".replace("\\u2713", "\u2713"), TrackpadFrames.text("""Hi "PC" \ ✓"""))
        assertEquals("""{"t":"k","k":"enter"}""", TrackpadFrames.key("enter"))
        assertEquals("""{"t":"k","k":"c","m":["ctrl","shift"]}""", TrackpadFrames.key("c", listOf("ctrl", "shift")))
    }

    @Test
    fun keyboardLiveDiffStreamsAutocorrectHotkeysAndCompaction() {
        val s = KeyboardLiveDiff.SENTINEL

        // Typing a word incrementally.
        val step1 = KeyboardLiveDiff.diff(s, "${s}teh", emptyList())
        assertEquals(listOf(KeyboardAction.Text("teh")), step1.actions)
        assertEquals("${s}teh", step1.nextBuffer)

        // Gboard autocorrects "teh" -> "the ".
        val step2 = KeyboardLiveDiff.diff("${s}teh", "${s}the ", emptyList())
        assertEquals(
            listOf(
                KeyboardAction.Key("backspace"),
                KeyboardAction.Key("backspace"),
                KeyboardAction.Text("he "),
            ),
            step2.actions,
        )
        assertEquals("${s}the ", step2.nextBuffer)

        // Backspacing when only sentinel remains emits backspace and restores sentinel.
        val emptyBksp = KeyboardLiveDiff.diff(s, "", emptyList())
        assertEquals(listOf(KeyboardAction.Key("backspace", emptyList())), emptyBksp.actions)
        assertEquals(s, emptyBksp.nextBuffer)

        // Armed Ctrl + 'c' sends a key combo, reverts buffer, and consumes modifier.
        val hotkey = KeyboardLiveDiff.diff("${s}abc", "${s}abcc", listOf("ctrl"))
        assertEquals(listOf(KeyboardAction.Key("c", listOf("ctrl"))), hotkey.actions)
        assertEquals("${s}abc", hotkey.nextBuffer)
        assertTrue(hotkey.consumedModifiers)

        // Enter/newline clears the buffer back to sentinel.
        val enter = KeyboardLiveDiff.diff("${s}hi", "${s}hi\n", emptyList())
        assertEquals(listOf(KeyboardAction.Key("enter")), enter.actions)
        assertEquals(s, enter.nextBuffer)
        assertFalse(enter.consumedModifiers)

        // Buffer compacts back to sentinel past 40 chars on a trailing space.
        val longPrev = s + "a".repeat(KeyboardLiveDiff.COMPACT_THRESHOLD)
        val compacted = KeyboardLiveDiff.diff(longPrev, "$longPrev ", emptyList())
        assertEquals(listOf(KeyboardAction.Text(" ")), compacted.actions)
        assertEquals(s, compacted.nextBuffer)
    }

    @Test
    fun voiceTypingThatSwallowsSentinelDoesNotResendTheSentence() {
        val s = KeyboardLiveDiff.SENTINEL
        // Streamed while composing: "Hey yo, this is a"
        val step1 = KeyboardLiveDiff.diff(s, "${s}Hey yo, this is a", emptyList(), composing = true)
        assertEquals(listOf(KeyboardAction.Text("Hey yo, this is a")), step1.actions)
        // Final commit replaces the whole span, sentinel included.
        val step2 = KeyboardLiveDiff.diff(step1.nextBuffer, "Hey yo, this is a test", emptyList(), composing = false)
        assertEquals(listOf(KeyboardAction.Text(" test")), step2.actions)
        assertEquals("${s}Hey yo, this is a test", step2.nextBuffer)
    }

    @Test
    fun longComposingTextIsNeverCompactedMidUtterance() {
        val s = KeyboardLiveDiff.SENTINEL
        val prev = s + "a".repeat(KeyboardLiveDiff.COMPACT_THRESHOLD)
        val composing = KeyboardLiveDiff.diff(prev, "$prev ", emptyList(), composing = true)
        assertEquals(listOf(KeyboardAction.Text(" ")), composing.actions)
        assertEquals("$prev ", composing.nextBuffer)
        // Gboard re-sending the same composing text changes nothing.
        val again = KeyboardLiveDiff.diff(composing.nextBuffer, "$prev ", emptyList(), composing = true)
        assertEquals(emptyList<KeyboardAction>(), again.actions)
    }

    @Test
    fun sentinelLostWithEditStillSendsOnlyTheDifference() {
        val s = KeyboardLiveDiff.SENTINEL
        val r = KeyboardLiveDiff.diff("${s}their", "there", emptyList())
        assertEquals(
            listOf(KeyboardAction.Key("backspace"), KeyboardAction.Key("backspace"), KeyboardAction.Text("re")),
            r.actions,
        )
        assertEquals("${s}there", r.nextBuffer)
    }
}

