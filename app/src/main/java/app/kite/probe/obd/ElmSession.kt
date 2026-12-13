package app.kite.probe.obd

/** A byte pipe to an ELM327 adapter: Bluetooth in the car, a simulator in tests and demos. */
interface ElmTransport {
    /** Sends the bytes of [text] (Kite adds the trailing CR). */
    suspend fun write(text: String)

    /** Reads what is available into [buffer], waiting up to [timeoutMs]. 0 on timeout, -1 when closed. */
    suspend fun read(buffer: ByteArray, timeoutMs: Long): Int

    fun close()
}

/** One request and its answer, with the round-trip time. */
class ElmResult(val command: String, val raw: String, val rttMs: Long, val reply: ElmReply)

class ObdRefusedException(command: String) : IllegalArgumentException("refused by the read-only guard: $command")
class ObdLinkException(message: String) : Exception(message)

/**
 * Sends one command at a time and reads until the '>' prompt. Every command
 * passes the read-only guard first. [onExchange] sees every exchange for the raw log.
 */
class ElmSession(
    private val transport: ElmTransport,
    private val nanoTime: () -> Long = System::nanoTime,
    private val onExchange: (ElmResult) -> Unit = {},
) {
    private val buffer = ByteArray(1024)
    private val text = StringBuilder(512)

    suspend fun send(command: String, timeoutMs: Long = 2_000): ElmResult {
        val cmd = ObdGuard.normalise(command)
        if (!ObdGuard.isAllowed(cmd)) throw ObdRefusedException(cmd)
        transport.write("$cmd\r")
        val start = nanoTime()
        text.setLength(0)
        var timedOut = false
        while (text.indexOf(">") < 0) {
            val left = timeoutMs - (nanoTime() - start) / 1_000_000
            if (left <= 0) {
                timedOut = true
                break
            }
            val n = transport.read(buffer, left)
            if (n < 0) throw ObdLinkException("the adapter closed the connection")
            for (i in 0 until n) text.append((buffer[i].toInt() and 0xFF).toChar())
        }
        val rtt = (nanoTime() - start) / 1_000_000
        val raw = text.toString()
        val reply = if (timedOut) ElmReply.Error("no answer within $timeoutMs ms") else ElmReply.parse(cmd, raw)
        return ElmResult(cmd, raw, rtt, reply).also(onExchange)
    }
}
