package app.kite.probe.report

/**
 * The traffic lights at the top of the report, one per question in
 * PROBE-SPEC "Purpose". Pure: built from the sections only.
 */
object ReportAnswers {
    const val GREEN = "green"
    const val AMBER = "amber"
    const val RED = "red"
    /** The check is not part of this build (the Play build has no stress test, D41). Screens and files leave it out. */
    const val NONE = "none"

    fun compute(
        device: DeviceSection?,
        graphics: GraphicsSection?,
        cameras: CamerasSection?,
        location: LocationSection?,
        sensors: SensorsSection?,
        obd: ObdSection?,
        stress: StressSection?,
        stressInBuild: Boolean = true,
    ): Answers {
        val q1 = tablet(device, graphics)
        val q2 = cameras(cameras)
        val q3 = obd(obd)
        val q4 = gpsSensors(location, sensors)
        val q5 = if (stressInBuild) stress(stress) else NONE to "Not in this build. The field-test app has the stress test."
        return Answers(q1.first, q2.first, q3.first, q4.first, q5.first, listOf(q1.second, q2.second, q3.second, q4.second, q5.second))
    }

    fun tablet(d: DeviceSection?, g: GraphicsSection?): Pair<String, String> {
        if (d == null) return RED to "The device check did not run."
        val ram = d.ramTotalMb
        if (ram != null && ram < 2_000) return RED to "Only $ram MB of memory: too little for recording and 3D."
        val avcEncoder = g?.codecs?.any { it.encoder && it.hardware == true && it.mime == "video/avc" } == true
        return when {
            g == null -> AMBER to "The graphics and codec check did not run."
            d.status == Status.OK && g.status == Status.OK && (ram ?: 0) >= 3_000 && avcEncoder ->
                GREEN to "${ram} MB memory, hardware H.264 encoder, all readings present."
            !avcEncoder -> AMBER to "No hardware H.264 encoder found: recording will be slow."
            else -> AMBER to "Some readings are missing or memory is under 3 GB (${ram ?: "?"} MB)."
        }
    }

    fun cameras(c: CamerasSection?): Pair<String, String> {
        if (c == null) return RED to "The camera check did not run."
        val main = c.list.filter { !it.physical }
        val usbVideo = c.usbDevices.any { d -> d.classes.any { it.startsWith("video") } }
        return when {
            main.isEmpty() && c.access?.road == "screen-capture" ->
                AMBER to "Cameras closed to apps; the screen capture of the maker's app works (${c.access?.screenCapture?.fps?.let { String.format(java.util.Locale.ROOT, "%.0f", it) } ?: "?"} fps)."
            main.isEmpty() && !usbVideo -> RED to "No camera found, neither in Android nor on USB." +
                if (c.access?.cameraApps?.isNotEmpty() == true) " The maker's camera app is there: run the screen capture test." else ""
            main.isEmpty() -> AMBER to "A USB video device is attached but Android does not list it as a camera (connection: ${c.connectionGuess})."
            main.any { it.stillFile != null } -> GREEN to "${main.size} camera(s) found, stills saved (connection: ${c.connectionGuess})."
            else -> AMBER to "${main.size} camera(s) found, but no still was taken."
        }
    }

    fun obd(o: ObdSection?): Pair<String, String> {
        if (o == null) return RED to "OBD was never connected."
        if (o.demo) return RED to "Only the demo car was used: no real car data."
        val supported = o.supportedPids.size
        val rpm = o.pids.firstOrNull { it.pid == "010C" }?.achievedHz ?: 0.0
        val speed = o.pids.firstOrNull { it.pid == "010D" }?.achievedHz ?: 0.0
        return when {
            supported == 0 -> RED to "The adapter answered but the car did not (ignition off?)."
            supported >= 5 && rpm >= 2 && speed >= 2 -> GREEN to "$supported values from the car; rpm and speed about ${"%.1f".format(java.util.Locale.ROOT, minOf(rpm, speed))} times a second."
            else -> AMBER to "$supported values from the car; rpm ${"%.1f".format(java.util.Locale.ROOT, rpm)}/s, speed ${"%.1f".format(java.util.Locale.ROOT, speed)}/s (2/s or more wanted)."
        }
    }

    fun gpsSensors(l: LocationSection?, s: SensorsSection?): Pair<String, String> {
        val gpsGood = l != null && l.samples > 0 && (l.accuracyMetersMedian ?: 99.0) <= 10.0
        val gpsAny = l != null && l.samples > 0
        val sensorsGood = s != null && s.status == Status.OK
        return when {
            gpsGood && sensorsGood -> GREEN to "GPS fixes with median accuracy ${l?.accuracyMetersMedian?.toInt()} m, all motion sensors present."
            gpsAny || sensorsGood -> AMBER to listOfNotNull(
                if (!gpsAny) "no GPS fix" else if (!gpsGood) "GPS accuracy worse than 10 m" else null,
                if (!sensorsGood) "some motion sensors missing" else null,
            ).joinToString(", ").replaceFirstChar { it.uppercase() } + "."
            else -> RED to "No GPS fix and the sensor check did not pass."
        }
    }

    fun stress(s: StressSection?): Pair<String, String> = when {
        s == null -> RED to "The stress test was not run."
        s.status == Status.NOT_RUN -> RED to "Not finished: it was still running when the report was built."
        s.status == Status.OK -> GREEN to "${s.camerasRecorded} camera(s) recorded for ${s.durationSec / 60} min without overheating."
        s.status == Status.PARTIAL -> AMBER to "Ran with problems: ${s.stoppedEarlyReason ?: "not every camera recorded"}."
        else -> RED to "No camera could record."
    }
}
