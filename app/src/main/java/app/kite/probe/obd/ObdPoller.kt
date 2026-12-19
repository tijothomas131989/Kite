package app.kite.probe.obd

/** What the adapter and the car said during start-up. */
data class ObdStartInfo(
    val elmVersion: String?,
    val description: String?,
    val adapterVoltage: Double?,
    val protocol: String?,
    val protocolNumber: String?,
    val isCan: Boolean,
    val supported: Set<Int>,
    val vin: String?,
    val faultCodes: List<String>,
    val notes: List<String>,
)

/**
 * Talks to the car through an [ElmSession]: start-up, supported-PID discovery,
 * then polling in groups. Fast PIDs every cycle, one medium PID every 2nd
 * cycle, one slow PID every 4th. Only PIDs the car supports are asked for.
 *
 * Latest values live in preallocated arrays indexed by PID, so a poll cycle
 * allocates nothing of its own beyond the reply text. Pure Kotlin, tested with [SimulatedCar].
 */
class ObdPoller(
    private val session: ElmSession,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    companion object {
        val FAST = intArrayOf(0x0C, 0x0D, 0x11)
        val MEDIUM = intArrayOf(0x04, 0x10, 0x0B, 0x5E)
        val SLOW = intArrayOf(0x42, 0x05, 0x2F, 0x0F, 0x5C, 0x46, 0x33, 0x01, 0xA6)
        val ONCE = intArrayOf(0x1C, 0x51, 0x31, 0x21)
        private const val RTT_SAMPLES = 64
        private const val MAX_FAILURES = 6
    }

    /** Latest decoded value per PID (NaN = none yet) and when it arrived (nanoTime). */
    val values = DoubleArray(256) { Double.NaN }
    val stampsNs = LongArray(256)

    /** Check-engine light and stored code count, from PID 01. */
    @Volatile var checkEngineOn: Boolean? = null
        private set
    @Volatile var storedCodeCount: Int? = null
        private set

    /** Last PID 01 answer (A, B, C, D) for the readiness monitors; preallocated, filled in place. */
    private val readinessBytes = IntArray(4)
    @Volatile private var readinessValid = false

    /** Readiness self-tests from the last PID 01 answer, or null if none yet. */
    fun readiness(): List<app.kite.probe.core.Monitor>? {
        if (!readinessValid) return null
        val r = readinessBytes
        return app.kite.probe.core.Readiness.decode(r[0], r[1], r[2], r[3])
    }

    // Per-PID statistics for the report.
    val answers = IntArray(256)
    val noData = IntArray(256)
    private val rtt = Array(256) { IntArray(RTT_SAMPLES) }
    private val rttCount = IntArray(256)
    private var pollStartNs = 0L

    var supported: Set<Int> = emptySet()
        private set
    var useMultiPid = false
    private var multiPidWorks: Boolean? = null
    private var cycle = 0
    private var mediumIndex = 0
    private var slowIndex = 0
    private var failures = 0
    private var isCan = false

    private var fast = IntArray(0)
    private var medium = IntArray(0)
    private var slow = IntArray(0)

    /**
     * Adapter set-up and first contact with the car. Throws [ObdLinkException] if the adapter does not answer.
     * [softReset] sends ATD (defaults, no reboot) instead of ATZ: some clones drop the Bluetooth link on ATZ (D79).
     */
    suspend fun start(softReset: Boolean = false): ObdStartInfo {
        val notes = ArrayList<String>()
        val resetCmd = if (softReset) "ATD" else "ATZ"
        val reset = session.send(resetCmd, 4_000)
        if (reset.reply is ElmReply.Error) throw ObdLinkException("adapter did not answer $resetCmd: ${(reset.reply as ElmReply.Error).message}")
        if (softReset) notes += "Started with ATD instead of ATZ (the link broke during an earlier start-up)."
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
            val r = session.send(c)
            if (r.reply !is ElmReply.Lines) notes += "$c: ${describe(r.reply)}"
        }
        val version = text(session.send("ATI"))
        val description = text(session.send("AT@1"))
        val voltage = text(session.send("ATRV"))?.let { ObdDecode.voltage(it) }

        // The first Mode 01 request makes the adapter search for the car's protocol.
        val first = session.send("0100", 12_000)
        val found = LinkedHashSet<Int>()
        when (val r = first.reply) {
            is ElmReply.Lines -> ObdDecode.mode01(r.lines)[0x00]?.let { found += ObdDecode.supportedPids(0x00, it) }
            else -> notes += "0100: ${describe(r)} (is the ignition on?)"
        }
        var base = 0x20
        while (base <= 0xC0 && base in found) {
            val r = session.send(Pids.request(base)).reply
            val data = (r as? ElmReply.Lines)?.let { ObdDecode.mode01(it.lines)[base] } ?: break
            found += ObdDecode.supportedPids(base, data)
            base += 0x20
        }
        val protocol = text(session.send("ATDP"))
        val protocolNumber = text(session.send("ATDPN"))
        isCan = protocolNumber?.let { ObdDecode.isCan(it) } ?: false
        supported = found.filter { it % 0x20 != 0 }.toSet()

        // One-off facts about the car.
        for (pid in ONCE) if (pid in supported) poll(pid)

        val vin = (session.send("0902", 5_000).reply as? ElmReply.Lines)?.let { ObdDecode.vin(it.lines) }
        if (vin == null) notes += "VIN: the car did not give one (common on older cars)"
        val codes = when (val r = session.send("03", 5_000).reply) {
            is ElmReply.Lines -> ObdDecode.faultCodes(r.lines, isCan)
            else -> emptyList()
        }

        fast = FAST.filter { it in supported }.toIntArray()
        medium = MEDIUM.filter { it in supported }.toIntArray()
        slow = SLOW.filter { it in supported }.toIntArray()
        if (0x2F !in supported) notes += "Fuel level (012F): this car does not report it"
        pollStartNs = nanoTime()
        return ObdStartInfo(version, description, voltage, protocol, protocolNumber, isCan, supported, vin, codes, notes)
    }

    /** One poll cycle. Throws [ObdLinkException] after repeated failures, so the caller can reconnect. */
    suspend fun cycle() {
        if (useMultiPid && isCan && multiPidWorks != false && fast.size > 1) {
            pollMany(fast)
        } else {
            for (pid in fast) poll(pid)
        }
        if (cycle % 2 == 0 && medium.isNotEmpty()) poll(medium[mediumIndex++ % medium.size])
        if (cycle % 4 == 1 && slow.isNotEmpty()) poll(slow[slowIndex++ % slow.size])
        cycle++
        if (failures >= MAX_FAILURES) throw ObdLinkException("$failures requests in a row failed")
    }

    /** Requests one PID and stores its value. */
    suspend fun poll(pid: Int) {
        val r = session.send(Pids.request(pid))
        when (val reply = r.reply) {
            is ElmReply.Lines -> {
                val data = ObdDecode.mode01(reply.lines)[pid]
                if (data == null) failures++ else {
                    store(pid, data, r.rttMs)
                    failures = 0
                }
            }
            is ElmReply.NoData -> {
                noData[pid]++
                failures = 0
            }
            is ElmReply.Error -> failures++
        }
    }

    /** Requests several PIDs at once (CAN only). Falls back to single PIDs for good if the car refuses. */
    private suspend fun pollMany(pids: IntArray) {
        val r = session.send("01" + pids.joinToString("") { Pids.hex2(it) })
        val reply = r.reply
        val data = (reply as? ElmReply.Lines)?.let { ObdDecode.mode01(it.lines) }
        if (data == null || data.isEmpty()) {
            multiPidWorks = false
            for (pid in pids) poll(pid)
            return
        }
        multiPidWorks = true
        failures = 0
        for (pid in pids) data[pid]?.let { store(pid, it, r.rttMs) }
    }

    private fun store(pid: Int, data: IntArray, rttMs: Long) {
        val def = Pids[pid] ?: return
        if (data.size < def.bytes) return
        values[pid] = def.decode(data)
        stampsNs[pid] = nanoTime()
        answers[pid]++
        rtt[pid][rttCount[pid] % RTT_SAMPLES] = rttMs.toInt()
        rttCount[pid]++
        if (pid == 0x01) {
            val (mil, count) = ObdDecode.monitorStatus(data)
            checkEngineOn = mil
            storedCodeCount = count
            if (data.size >= 4) {
                for (i in 0..3) readinessBytes[i] = data[i]
                readinessValid = true
            }
        }
    }

    /** Whether multi-PID requests were tried and worked (null = not tried). */
    val multiPidResult: Boolean? get() = multiPidWorks

    /** Answers per second for a PID since polling started. */
    fun achievedHz(pid: Int): Double {
        val sec = (nanoTime() - pollStartNs) / 1e9
        return if (sec <= 0) 0.0 else answers[pid] / sec
    }

    /** Median round trip over the last 64 answers, null if none. */
    fun rttMedianMs(pid: Int): Int? {
        val n = minOf(rttCount[pid], RTT_SAMPLES)
        if (n == 0) return null
        val copy = rtt[pid].copyOf(n)
        copy.sort()
        return copy[n / 2]
    }

    /** Latest value if it is newer than [maxAgeMs], else null. */
    fun fresh(pid: Int, maxAgeMs: Long = 3_000): Double? {
        val v = values[pid]
        if (v.isNaN()) return null
        return if ((nanoTime() - stampsNs[pid]) / 1_000_000 <= maxAgeMs) v else null
    }

    private fun text(r: ElmResult): String? = (r.reply as? ElmReply.Lines)?.lines?.lastOrNull()

    private fun describe(r: ElmReply): String = when (r) {
        is ElmReply.Lines -> r.lines.joinToString(" ")
        is ElmReply.NoData -> "NO DATA"
        is ElmReply.Error -> r.message
    }
}
