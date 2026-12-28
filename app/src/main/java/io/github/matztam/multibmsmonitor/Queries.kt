package io.github.matztam.multibmsmonitor

/** Base for makes that send frames: finds them in the stream, whatever pieces Bluetooth delivers. */
abstract class FrameDriver : Driver() {
    private var buffer = ByteArray(0)

    /** Length of the frame that starts at the beginning of [b]; 0 = not enough data yet, -1 = no frame starts here. */
    protected abstract fun frameLength(b: ByteArray): Int
    protected abstract fun valid(f: ByteArray): Boolean
    protected abstract fun onFrame(f: ByteArray): List<Event>

    override fun onSilence() { buffer = ByteArray(0) }

    override fun receive(chunk: ByteArray): List<Event> {
        buffer += chunk
        val events = mutableListOf<Event>()
        while (true) events += onFrame(nextFrame() ?: return events)
    }

    private fun nextFrame(): ByteArray? {
        while (buffer.isNotEmpty()) {
            val n = frameLength(buffer)
            if (n == 0 || n > buffer.size) return null
            if (n > 0) {
                val f = buffer.copyOf(n)
                if (valid(f)) {
                    buffer = buffer.copyOfRange(n, buffer.size)
                    return f
                }
            }
            buffer = buffer.copyOfRange(1, buffer.size)
        }
        return null
    }
}

/** Base for makes that are asked one or more questions per reading. */
abstract class QueryDriver : FrameDriver() {
    protected abstract val queries: List<Int>

    /** Asked once; not every device answers it. */
    protected open val infoQuery: Int? = null
    /** Set if readings cannot be interpreted without the info. */
    protected open val infoFirst = false
    /** Number of ways to ask, tried in turn until one is answered. */
    protected open val variants = 1
    protected var variant = 0
        private set

    private val replies = mutableMapOf<Int, ByteArray>()
    private var asked: Int? = null
    private var answered = false
    private var infoDone = false

    /** Between two readings; whatever arrives now was not asked for and must not speed things up. */
    private var pausing = false

    protected abstract fun command(query: Int): ByteArray
    /** Which question a frame answers. */
    protected abstract fun queryOf(f: ByteArray): Int?
    protected abstract fun parse(replies: Map<Int, ByteArray>): Live?
    protected open fun info(f: ByteArray): Info? = null
    /** The next question, or null if there is enough for a reading. */
    protected open fun next(replies: Map<Int, ByteArray>): Int? = queries.firstOrNull { it !in replies }

    private fun current() = asked ?: queries.first()

    override fun request(): ByteArray? {
        pausing = false
        return command(current())
    }

    override fun onSilence() {
        super.onSilence()
        if (asked != null && asked == infoQuery) infoDone = true
        else if (!answered) variant = (variant + 1) % variants
        replies.clear()
        asked = null
    }

    override fun onFrame(f: ByteArray): List<Event> {
        val query = queryOf(f)
        if (pausing || query != current()) return emptyList()
        answered = true
        if (query == infoQuery) {
            infoDone = true
            asked = null
            return listOfNotNull(info(f)?.let(Event::Device), Event.Next(0))
        }
        replies[query] = f
        asked = next(replies)
        if (asked != null) return listOf(Event.Next(0))
        val askInfo = !infoDone && infoQuery != null
        val live = if (askInfo && infoFirst) null else parse(replies)
        replies.clear()
        if (askInfo) asked = infoQuery else pausing = true
        return listOfNotNull(live?.let(Event::Reading), Event.Next(if (askInfo) 0 else POLL_MS))
    }
}

/** A Modbus request that reads [count] registers or bits. */
internal fun modbusRead(device: Int, function: Int, first: Int, count: Int): ByteArray {
    val b = bytes(device, function, first shr 8, first and 0xFF, count shr 8, count and 0xFF, 0, 0)
    val c = crcModbus(b, 0, 6)
    b[6] = c.toByte()
    b[7] = (c shr 8).toByte()
    return b
}

/** Frame length for replies to [modbusRead], see [FrameDriver.frameLength]. */
internal fun modbusLength(b: ByteArray, device: (Int) -> Boolean, function: (Int) -> Boolean): Int = when {
    !device(b.u8(0)) || b.size > 1 && !function(b.u8(1)) -> -1
    b.size < 3 -> 0
    else -> b.u8(2) + 5
}

internal fun modbusValid(f: ByteArray) = crcModbus(f, 0, f.size - 2) == f.u16(f.size - 2)
