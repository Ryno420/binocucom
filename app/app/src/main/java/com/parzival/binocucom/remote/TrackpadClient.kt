package com.parzival.binocucom.remote

import com.parzival.binocucom.data.Connection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.hypot

enum class TrackpadStatus {
    NotPaired,
    Connecting,
    Connected,
    Disconnected,
    AuthFailed,
    /** The PC's kill switch is on (`token_cli remote-off`). */
    RemoteOff,
    /** The server closed the session after 2 hours with no input. */
    IdleClosed,
}

/** Server close codes, see server/binocucom/remote.py. */
internal const val CLOSE_REMOTE_OFF = 4403
internal const val CLOSE_IDLE = 4408

/** Converts an HTTP(S) base server URL to its `/remote/ws` WebSocket URL. */
internal fun trackpadWsUrl(baseUrl: String): String {
    val trimmed = baseUrl.trimEnd('/')
    val wsBase = when {
        trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
        trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.substring(7)
        else -> trimmed
    }
    return "$wsBase/remote/ws"
}

/** Accumulates sub-pixel pointer and scroll motion so slow moves stay smooth and packets coalesce cleanly. */
internal class TrackpadAccumulator {
    private var moveRemX = 0f
    private var moveRemY = 0f
    private var scrollRemX = 0f
    private var scrollRemY = 0f

    fun addMove(dxDp: Float, dyDp: Float, sensitivity: Float) {
        val speed = hypot(dxDp, dyDp)
        val accel = 1f + (speed / 18f).coerceAtMost(0.9f)
        val scale = sensitivity * 0.85f * accel
        moveRemX += dxDp * scale
        moveRemY += dyDp * scale
    }

    fun addScroll(dxDp: Float, dyDp: Float) {
        // Gentle acceleration so slow positioning stays exact while hard flicks cover ground.
        val speed = hypot(dxDp, dyDp)
        val accel = 1f + (speed / 24f).coerceAtMost(0.9f)
        val scale = SCROLL_UNITS_PER_DP * accel
        // Natural scrolling: dragging up (dy < 0) scrolls down (Win32 wheel < 0).
        scrollRemX += -dxDp * scale
        scrollRemY += dyDp * scale
    }

    fun drainMove(): Pair<Int, Int>? {
        val ix = moveRemX.toInt()
        val iy = moveRemY.toInt()
        if (ix == 0 && iy == 0) return null
        moveRemX -= ix
        moveRemY -= iy
        return ix to iy
    }

    fun drainScroll(): Pair<Int, Int>? {
        val ix = scrollRemX.toInt()
        val iy = scrollRemY.toInt()
        if (ix == 0 && iy == 0) return null
        scrollRemX -= ix
        scrollRemY -= iy
        return ix to iy
    }

    fun clear() {
        moveRemX = 0f
        moveRemY = 0f
        scrollRemX = 0f
        scrollRemY = 0f
    }

    private companion object {
        const val SCROLL_UNITS_PER_DP = 5.5f
    }
}

internal data class FlingStep(
    val dxDp: Float,
    val dyDp: Float,
    val nextVx: Float,
    val nextVy: Float,
    val done: Boolean,
)

/**
 * Rolling-window velocity estimator for 2-finger scroll gestures so lift-off jitter
 * or straggler-finger release does not wipe out flick momentum.
 */
internal class ScrollVelocityTracker(
    private val windowMs: Long = 140L,
    private val maxStaleMs: Long = 180L,
    private val momentumMultiplier: Float = 1.25f,
) {
    private data class Sample(val timeMs: Long, val dxDp: Float, val dyDp: Float)

    private val samples = ArrayDeque<Sample>()

    fun add(timeMs: Long, dxDp: Float, dyDp: Float) {
        samples.addLast(Sample(timeMs, dxDp, dyDp))
        while (samples.isNotEmpty() && timeMs - samples.first().timeMs > windowMs) {
            samples.removeFirst()
        }
    }

    fun velocityDpPerSec(nowMs: Long): Pair<Float, Float> {
        val last = samples.lastOrNull() ?: return 0f to 0f
        if (nowMs - last.timeMs > maxStaleMs) return 0f to 0f
        var sumX = 0f
        var sumY = 0f
        for (sample in samples) {
            sumX += sample.dxDp
            sumY += sample.dyDp
        }
        val dtSec = (last.timeMs - samples.first().timeMs).coerceAtLeast(35L) / 1000f
        return ((sumX / dtSec) * momentumMultiplier) to ((sumY / dtSec) * momentumMultiplier)
    }

    fun clear() {
        samples.clear()
    }
}

/** Exponential-friction inertial scroll decay so a hard 2-finger flick coasts smoothly to rest. */
internal object ScrollFling {
    const val MIN_LAUNCH_DP_PER_SEC = 120f
    const val STOP_SPEED_DP_PER_SEC = 24f
    const val MAX_LAUNCH_DP_PER_SEC = 3200f
    const val FRICTION_PER_SEC = 2.6f

    fun clampLaunchVelocity(vx: Float, vy: Float): Pair<Float, Float>? {
        val speed = hypot(vx, vy)
        if (speed < MIN_LAUNCH_DP_PER_SEC) return null
        if (speed <= MAX_LAUNCH_DP_PER_SEC) return vx to vy
        val scale = MAX_LAUNCH_DP_PER_SEC / speed
        return (vx * scale) to (vy * scale)
    }

    fun step(vx: Float, vy: Float, dtSec: Float): FlingStep {
        val decay = exp(-FRICTION_PER_SEC * dtSec)
        val nextVx = vx * decay
        val nextVy = vy * decay
        val dxDp = ((vx + nextVx) * 0.5f) * dtSec
        val dyDp = ((vy + nextVy) * 0.5f) * dtSec
        val done = hypot(nextVx, nextVy) < STOP_SPEED_DP_PER_SEC
        return FlingStep(dxDp = dxDp, dyDp = dyDp, nextVx = nextVx, nextVy = nextVy, done = done)
    }
}

internal sealed interface KeyboardAction {
    data class Text(val text: String) : KeyboardAction
    data class Key(val key: String, val mods: List<String> = emptyList()) : KeyboardAction
}

internal data class DiffResult(
    val nextBuffer: String,
    val actions: List<KeyboardAction>,
    val consumedModifiers: Boolean = false,
)

/**
 * Diffs IME field changes against a zero-width sentinel so Gboard swipe-typing,
 * autocorrect revisions, backspaces, and armed modifier hotkeys stream smoothly.
 */
internal object KeyboardLiveDiff {
    const val SENTINEL = "\u200B"
    const val COMPACT_THRESHOLD = 40

    /**
     * @param composing true while the IME still has an active composing region (voice typing,
     *   swipe, autocorrect). The buffer is then never reset or rewritten, because doing that under
     *   the IME makes it re-commit the whole utterance, which typed it twice on the PC.
     */
    fun diff(
        previous: String,
        current: String,
        activeMods: List<String>,
        composing: Boolean = false,
    ): DiffResult {
        if (previous == current) {
            return DiffResult(nextBuffer = current, actions = emptyList(), consumedModifiers = false)
        }
        if (current.isEmpty()) {
            return DiffResult(
                nextBuffer = SENTINEL,
                actions = listOf(KeyboardAction.Key("backspace", activeMods)),
                consumedModifiers = activeMods.isNotEmpty(),
            )
        }

        // Always diff the text after the sentinel against what was already sent. Some IMEs
        // (Gboard voice typing) swallow the sentinel into their composing span; treating that as
        // brand-new text re-sent the whole sentence.
        val prevBody = previous.removePrefix(SENTINEL)
        val curBody = current.removePrefix(SENTINEL)
        val minLen = minOf(prevBody.length, curBody.length)
        var prefix = 0
        while (prefix < minLen && prevBody[prefix] == curBody[prefix]) {
            prefix++
        }
        val deletes = prevBody.length - prefix
        val inserted = curBody.substring(prefix)

        if (activeMods.isNotEmpty() && deletes == 0 && inserted.length == 1) {
            hotkeyName(inserted[0])?.let { keyName ->
                return DiffResult(
                    nextBuffer = previous,
                    actions = listOf(KeyboardAction.Key(keyName, activeMods)),
                    consumedModifiers = true,
                )
            }
        }

        val actions = mutableListOf<KeyboardAction>()
        repeat(deletes) { actions.add(KeyboardAction.Key("backspace")) }
        if (inserted.isNotEmpty()) {
            actions.addAll(buildTextActions(inserted, emptyList()))
        }
        val nextBuffer = when {
            composing -> current
            inserted.contains('\n') -> SENTINEL
            else -> compact(SENTINEL + curBody)
        }
        return DiffResult(nextBuffer = nextBuffer, actions = actions, consumedModifiers = false)
    }

    private fun buildTextActions(raw: String, activeMods: List<String>): List<KeyboardAction> {
        if (raw.isEmpty()) return emptyList()
        if (activeMods.isNotEmpty() && raw.length == 1) {
            hotkeyName(raw[0])?.let { return listOf(KeyboardAction.Key(it, activeMods)) }
        }
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
        val actions = mutableListOf<KeyboardAction>()
        val parts = normalized.split('\n')
        parts.forEachIndexed { idx, part ->
            if (part.isNotEmpty()) actions.add(KeyboardAction.Text(part))
            if (idx < parts.lastIndex) actions.add(KeyboardAction.Key("enter"))
        }
        return actions
    }

    private fun hotkeyName(ch: Char): String? = when (ch) {
        in 'a'..'z', in 'A'..'Z' -> ch.lowercaseChar().toString()
        in '0'..'9' -> ch.toString()
        ' ' -> "space"
        '\n' -> "enter"
        '\t' -> "tab"
        else -> null
    }

    private fun compact(text: String): String =
        if (text.length > COMPACT_THRESHOLD && text.endsWith(' ')) SENTINEL else text
}

internal object TrackpadFrames {
    fun move(dx: Int, dy: Int): String = """{"t":"m","dx":$dx,"dy":$dy}"""
    fun click(button: String): String = """{"t":"c","b":"$button"}"""
    fun down(button: String): String = """{"t":"d","b":"$button"}"""
    fun up(button: String): String = """{"t":"u","b":"$button"}"""
    fun scroll(dx: Int, dy: Int): String = """{"t":"s","dx":$dx,"dy":$dy}"""
    fun text(value: String): String = """{"t":"txt","s":${JsonPrimitive(value)}}"""
    fun key(key: String, mods: List<String> = emptyList()): String {
        if (mods.isEmpty()) return """{"t":"k","k":${JsonPrimitive(key)}}"""
        val modList = mods.joinToString(",") { JsonPrimitive(it).toString() }
        return """{"t":"k","k":${JsonPrimitive(key)},"m":[$modList]}"""
    }
}

/** Streams trackpad gestures over a single authenticated WebSocket to `binocucom-server`. */
class TrackpadClient(baseClient: OkHttpClient) {
    private val wsClient = baseClient.newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val accumulator = TrackpadAccumulator()
    private var flushJob: Job? = null
    private var socket: WebSocket? = null
    private var currentConnection: Connection? = null
    private var leftHeld = false
    private var closed = false

    private val statusState = MutableStateFlow(TrackpadStatus.Connecting)
    val status: StateFlow<TrackpadStatus> = statusState.asStateFlow()

    fun connect(connection: Connection?) {
        synchronized(lock) {
            if (closed) return
            currentConnection = connection
            disconnectSocketLocked(releaseLeft = true)
            if (connection == null) {
                statusState.value = TrackpadStatus.NotPaired
                return
            }
            statusState.value = TrackpadStatus.Connecting
            val req = Request.Builder()
                .url(trackpadWsUrl(connection.url))
                .header("Authorization", "Bearer ${connection.token}")
                .build()
            lateinit var openedSocket: WebSocket
            openedSocket = wsClient.newWebSocket(
                req,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        synchronized(lock) {
                            if (socket === webSocket && !closed) {
                                statusState.value = TrackpadStatus.Connected
                                startFlusherLocked()
                            }
                        }
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        synchronized(lock) {
                            if (socket === webSocket) {
                                leftHeld = false
                                stopFlusherLocked()
                                statusState.value = when (code) {
                                    1008 -> TrackpadStatus.AuthFailed
                                    CLOSE_REMOTE_OFF -> TrackpadStatus.RemoteOff
                                    CLOSE_IDLE -> TrackpadStatus.IdleClosed
                                    else -> TrackpadStatus.Disconnected
                                }
                            }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        synchronized(lock) {
                            if (socket === webSocket) {
                                leftHeld = false
                                stopFlusherLocked()
                                statusState.value = if (response?.code == 401) {
                                    TrackpadStatus.AuthFailed
                                } else {
                                    TrackpadStatus.Disconnected
                                }
                            }
                        }
                    }
                },
            )
            socket = openedSocket
        }
    }

    fun reconnect() {
        val conn = synchronized(lock) { currentConnection }
        connect(conn)
    }

    fun sendMove(dxDp: Float, dyDp: Float, sensitivity: Float) {
        synchronized(lock) {
            if (socket != null && statusState.value == TrackpadStatus.Connected) {
                accumulator.addMove(dxDp, dyDp, sensitivity)
            }
        }
    }

    fun sendScroll(dxDp: Float, dyDp: Float) {
        synchronized(lock) {
            if (socket != null && statusState.value == TrackpadStatus.Connected) {
                accumulator.addScroll(dxDp, dyDp)
            }
        }
    }

    fun sendClick(button: String) {
        synchronized(lock) {
            flushPendingLocked()
            socket?.send(TrackpadFrames.click(button))
        }
    }

    fun sendDown(button: String) {
        synchronized(lock) {
            flushPendingLocked()
            if (button == "left") leftHeld = true
            socket?.send(TrackpadFrames.down(button))
        }
    }

    fun sendUp(button: String) {
        synchronized(lock) {
            flushPendingLocked()
            if (button == "left") leftHeld = false
            socket?.send(TrackpadFrames.up(button))
        }
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        synchronized(lock) {
            val ws = socket ?: return
            if (statusState.value != TrackpadStatus.Connected) return
            flushPendingLocked()
            var offset = 0
            while (offset < text.length) {
                val end = (offset + 400).coerceAtMost(text.length)
                ws.send(TrackpadFrames.text(text.substring(offset, end)))
                offset = end
            }
        }
    }

    fun sendKey(key: String, mods: List<String> = emptyList()) {
        synchronized(lock) {
            val ws = socket ?: return
            if (statusState.value != TrackpadStatus.Connected) return
            flushPendingLocked()
            ws.send(TrackpadFrames.key(key, mods))
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            disconnectSocketLocked(releaseLeft = true)
        }
        scope.cancel()
    }

    private fun startFlusherLocked() {
        if (flushJob?.isActive == true) return
        flushJob = scope.launch {
            while (isActive) {
                delay(16L)
                synchronized(lock) { flushPendingLocked() }
            }
        }
    }

    private fun stopFlusherLocked() {
        flushJob?.cancel()
        flushJob = null
        accumulator.clear()
    }

    private fun flushPendingLocked() {
        val ws = socket ?: return
        accumulator.drainMove()?.let { (dx, dy) -> ws.send(TrackpadFrames.move(dx, dy)) }
        accumulator.drainScroll()?.let { (dx, dy) -> ws.send(TrackpadFrames.scroll(dx, dy)) }
    }

    private fun disconnectSocketLocked(releaseLeft: Boolean) {
        stopFlusherLocked()
        val prev = socket
        if (prev != null && releaseLeft && leftHeld) {
            prev.send(TrackpadFrames.up("left"))
        }
        leftHeld = false
        socket = null
        prev?.close(1000, "closed")
    }
}
