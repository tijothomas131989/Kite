package app.kite.probe.report

import java.util.Locale

/**
 * report.html: one self-contained page (inline CSS, no scripts, no links
 * out), readable on a phone, traffic lights first. [tabletOnly] makes the
 * separate tablet report: device, graphics, cameras, sensors and inputs.
 * Pure: tested in ReportHtmlTest.
 */
object ReportHtml {
    private val QUESTIONS = listOf(
        "Is this tablet good enough?",
        "Can it see the car's cameras?",
        "Can it read the car (OBD-II)?",
        "Are GPS and motion sensors usable?",
        "Does it survive recording everything?",
    )

    fun render(r: ProbeReport, tabletOnly: Boolean = false): String {
        val h = Html()
        val model = listOfNotNull(r.device?.manufacturer, r.device?.model).joinToString(" ").ifEmpty { "unknown tablet" }
        val title = if (tabletOnly) "Kite tablet report: $model" else "Kite Probe report: $model"
        h.raw("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        h.raw("<title>").text(title).raw("</title><style>").raw(CSS).raw("</style></head><body><main>")
        h.raw("<h1>").text(title).raw("</h1>")
        h.raw("<p class=\"meta\">").text("Created ${r.createdAt} · Kite Probe ${r.app.version}" + (r.app.commit?.let { " ($it)" } ?: "")).raw("<br>")
        h.text(
            "Options: location " + (if (r.options.reduceLocation) "rounded to about 110 m" else "full precision") +
                ", VIN " + (if (r.options.omitVin) "left out" else "included") +
                ", photos and clips " + (if (r.options.omitMedia) "left out" else "included") +
                ", app runs " + (if (r.options.allRuns) "all" else "newest only") + (r.options.runsIncluded?.let { " ($it)" } ?: "") + ".",
        ).raw("</p>")

        if (!tabletOnly) answers(h, r.answers)
        val problems = r.crashes + r.unexpectedStops
        if (problems.isNotEmpty()) {
            h.raw("<div class=\"warn\">").text("Problems recorded: " + problems.joinToString(" · ") + ". Details in diagnostics/problems/.").raw("</div>")
        }
        if (!tabletOnly && r.testRun.isNotEmpty()) {
            h.raw("<h2>").text("Test steps").raw("</h2><ul>")
            r.testRun.forEach { h.raw("<li>").text(it).raw("</li>") }
            h.raw("</ul>")
        }
        device(h, r.device)
        graphics(h, r.graphics)
        cameras(h, r.cameras)
        sensors(h, r.sensors)
        inputs(h, r.inputs)
        if (!tabletOnly) {
            location(h, r.location)
            obd(h, r.obd)
            crossCheck(h, r.crossCheck)
            if (r.answers.q5Stress != ReportAnswers.NONE) stress(h, r.stress)
            r.carProfile?.let {
                h.raw("<section><h2>Car settings</h2><pre>").text(it).raw("</pre></section>")
            }
        }
        h.raw("<footer>").text("Made on the tablet by Kite Probe, offline. Field names match report.json.").raw("</footer>")
        h.raw("</main></body></html>")
        return h.toString()
    }

    private fun answers(h: Html, a: Answers) {
        val lights = listOf(a.q1Tablet, a.q2Cameras, a.q3Obd, a.q4GpsSensors, a.q5Stress)
        h.raw("<section><h2>Summary</h2><ol class=\"lights\">")
        lights.forEachIndexed { i, light ->
            if (light == ReportAnswers.NONE) return@forEachIndexed
            h.raw("<li><span class=\"dot $light\">").text(light).raw("</span><b>").text(QUESTIONS[i]).raw("</b><br><span class=\"why\">")
                .text(a.why.getOrNull(i) ?: "").raw("</span></li>")
        }
        h.raw("</ol></section>")
    }

    private fun section(h: Html, title: String, status: Status?, notes: String?) {
        h.raw("<section><h2>").text(title).raw(" <span class=\"st ${status?.name?.lowercase() ?: "not_run"}\">")
            .text(status?.name?.lowercase()?.replace('_', ' ') ?: "not run").raw("</span></h2>")
        if (!notes.isNullOrBlank()) {
            h.raw("<ul class=\"notes\">")
            notes.lines().filter { it.isNotBlank() }.forEach { h.raw("<li>").text(it).raw("</li>") }
            h.raw("</ul>")
        }
    }

    private fun rows(h: Html, vararg kv: Pair<String, Any?>) {
        h.raw("<table class=\"kv\">")
        for ((k, v) in kv) h.raw("<tr><th>").text(k).raw("</th><td>").text(show(v)).raw("</td></tr>")
        h.raw("</table>")
    }

    private fun table(h: Html, head: List<String>, body: List<List<Any?>>) {
        if (body.isEmpty()) return
        h.raw("<div class=\"scroll\"><table class=\"grid\"><tr>")
        head.forEach { h.raw("<th>").text(it).raw("</th>") }
        h.raw("</tr>")
        for (row in body) {
            h.raw("<tr>")
            row.forEach { h.raw("<td>").text(show(it)).raw("</td>") }
            h.raw("</tr>")
        }
        h.raw("</table></div>")
    }

    private fun device(h: Html, d: DeviceSection?) {
        section(h, "Tablet", d?.status, d?.notes)
        if (d != null) {
            rows(
                h,
                "Maker and model" to "${d.manufacturer ?: "?"} ${d.model ?: ""}",
                "Chip" to d.soc,
                "CPU" to listOfNotNull(d.cpu.cores?.let { "$it cores" }, d.cpu.coreTypes.joinToString().ifEmpty { null }, d.cpu.maxFreqMhz.joinToString("/").ifEmpty { null }?.let { "$it MHz" }).joinToString(", "),
                "Android" to "${d.android.release} (API ${d.android.sdk}), patch ${d.android.securityPatch}",
                "Memory" to "${d.ramTotalMb} MB total, ${d.ramAvailableMb} MB free" + if (d.lowRamDevice == true) ", low-RAM device" else "",
                "Storage" to "${d.storage.totalMb} MB total, ${d.storage.freeMb} MB free",
                "Screen" to "${d.display.widthPx}×${d.display.heightPx}, ${d.display.densityDpi} dpi, ${d.display.refreshRates.joinToString("/")} Hz",
                "Battery" to when (d.battery.present) { false -> "none (powered by the car)"; else -> "${d.battery.percent}%" + if (d.battery.charging == true) ", charging" else "" },
                "USB host" to d.usbHost,
                "Heat" to d.thermalStatus,
                "ABIs" to d.abis.joinToString(),
                "Kernel" to d.os?.kernel,
            )
        }
        h.raw("</section>")
    }

    private fun graphics(h: Html, g: GraphicsSection?) {
        section(h, "Graphics and video codecs", g?.status, g?.notes)
        if (g != null) {
            rows(h, "OpenGL ES" to g.gles.version, "GPU" to "${g.gles.vendor ?: ""} ${g.gles.renderer ?: ""}".trim(), "Vulkan" to g.vulkan.version)
            table(
                h, listOf("Codec", "Type", "Kind", "HW", "Max size", "fps@1080p", "Instances (claimed / opened)"),
                g.codecs.map {
                    listOf(it.name, it.mime.removePrefix("video/"), if (it.encoder) "encoder" else "decoder", it.hardware, "${it.maxWidth}×${it.maxHeight}", it.maxFps1080p, "${it.maxInstances ?: "?"} / ${it.instancesOpened ?: "not tested"}")
                },
            )
        }
        h.raw("</section>")
    }

    private fun cameras(h: Html, c: CamerasSection?) {
        section(h, "Cameras", c?.status, c?.notes)
        if (c != null) {
            rows(
                h,
                "Connection guess" to c.connectionGuess,
                "Can run together" to c.concurrentCameraSets.joinToString("; ") { it.joinToString("+") }.ifEmpty { "not reported" },
                "External camera support" to c.externalCameraFeature,
            )
            c.access?.let { a ->
                rows(
                    h,
                    "Road to the car cameras" to a.road,
                    "What to do" to a.advice,
                    "Cameras Android hides" to a.hiddenIds.joinToString().ifEmpty { "none" },
                    "Camera apps" to a.cameraApps.joinToString { "${it.label} (${it.packageName} ${it.version ?: ""})" }.ifEmpty { "none found" },
                    "Screen capture test" to (a.screenCapture?.let { r -> "${r.width}×${r.height}, ${r.frames} frames in ${fmt(r.seconds, 1)} s = ${r.fps?.let { fmt(it, 1) } ?: "?"} fps, brightness ${r.meanLuma?.let { fmt(it, 0) } ?: "?"}" + (r.problem?.let { p -> ". $p" } ?: "") } ?: "not run"),
                )
                table(h, listOf("Video device", "Driver", "Exists", "Readable", "Writable"), a.videoNodes.map { listOf(it.path, it.name, it.exists, it.readable, it.writable) })
                table(h, listOf("Camera property", "Value"), a.systemProps.map { listOf(it.key, it.value) })
            }
            table(
                h, listOf("Id", "Facing", "Level", "Sensor mm", "Pixels", "Focal mm", "FOV h/v°", "Calibration", "Still", "Clip"),
                c.list.map {
                    listOf(
                        it.id + if (it.physical) " (physical)" else "", it.facing, it.hardwareLevel,
                        it.sensor.physicalMm?.joinToString("×") { v -> fmt(v.toDouble(), 2) },
                        it.sensor.activeArray?.joinToString("×"),
                        it.lens.focalLengthsMm.joinToString { v -> fmt(v.toDouble(), 2) },
                        it.lens.fovDegrees?.let { f -> fmt(f, 0) + "/" + fmt(it.lens.fovVerticalDegrees ?: 0.0, 0) },
                        if (it.lens.intrinsic != null) "factory" else "not provided",
                        it.stillFile, it.clipFile,
                    )
                },
            )
            table(
                h, listOf("USB vendor:product", "Name", "Classes", "Video formats"),
                c.usbDevices.map {
                    listOf(String.format(Locale.ROOT, "%04x:%04x", it.vendorId, it.productId), listOfNotNull(it.manufacturer, it.product).joinToString(" ").ifEmpty { it.name }, it.classes.joinToString(), it.videoFormats.joinToString("; ").ifEmpty { if (it.descriptorHex == null) "not read (no permission)" else "none" })
                },
            )
        }
        h.raw("</section>")
    }

    private fun sensors(h: Html, s: SensorsSection?) {
        section(h, "Sensors", s?.status, s?.notes)
        if (s != null) {
            table(
                h, listOf("Type", "Name", "Vendor", "Range", "Max rate (claimed)", "Measured Hz", "Log"),
                s.list.map { listOf(it.type, it.name, it.vendor, it.range, if (it.minDelayUs > 0) fmt(1e6 / it.minDelayUs, 0) + " Hz" else "on change", it.achievedHz?.let { v -> fmt(v.toDouble(), 0) }, it.file) },
            )
        }
        h.raw("</section>")
    }

    private fun inputs(h: Html, i: InputsSection?) {
        section(h, "Inputs", i?.status, i?.notes)
        if (i != null) {
            rows(h, "Touch screen" to i.touchscreen, "Most fingers seen" to i.maxTouchPointsSeen, "Buttons pressed" to i.keysPressed.joinToString().ifEmpty { "none tested" })
            table(h, listOf("Device", "Sources", "Keyboard", "External"), i.devices.map { listOf(it.name, it.sources.joinToString(), it.keyboardType, it.external) })
        }
        h.raw("</section>")
    }

    private fun location(h: Html, l: LocationSection?) {
        section(h, "Location", l?.status, l?.notes)
        if (l != null) {
            rows(
                h,
                "Fixes logged" to l.samples,
                "Median accuracy" to l.accuracyMetersMedian?.let { fmt(it, 1) + " m" },
                "Most satellites used" to l.satellitesUsedMax,
                "Constellations" to l.constellations.joinToString(),
                "Raw GNSS measurements" to l.rawMeasurements,
                "Log" to l.file,
            )
        }
        h.raw("</section>")
    }

    private fun obd(h: Html, o: ObdSection?) {
        section(h, "OBD-II" + if (o?.demo == true) " (demo car, not real)" else "", o?.status, o?.notes)
        if (o != null) {
            rows(
                h,
                "Adapter" to listOfNotNull(o.adapter.name, o.adapter.elmVersion).joinToString(", "),
                "Voltage at the port" to o.adapter.voltage?.let { fmt(it, 1) + " V" },
                "Protocol" to o.adapter.protocol,
                "Several values per request" to o.adapter.multiPidWorks,
                "VIN" to (o.vin ?: "left out or not read"),
                "Stored fault codes" to o.faultCodes.joinToString().ifEmpty { "none" },
                "Values the car offers" to o.supportedPids.size,
            )
            table(
                h, listOf("PID", "Value", "Samples", "Per second", "Round trip ms", "No data"),
                o.pids.map { listOf(it.pid, "${it.name} (${it.unit})", it.samples, it.achievedHz?.let { v -> fmt(v, 1) }, it.roundTripMsMedian, it.noDataCount) },
            )
            // OBD LAB (plan 2.11): which Mode 01 PIDs the car offers, by block (0100, 0120, 0140, 0160).
            val offered = o.supportedPids.mapNotNull { app.kite.probe.domain.usecase.PidGrid.parse(it) }.toSet()
            table(
                h, listOf("Mode 01 PIDs", "Offered", "Which"),
                app.kite.probe.domain.usecase.PidGrid.blocks(offered).map { b ->
                    listOf(b.range, "${b.offered.size} of ${b.pids.size}", b.offered.joinToString(" ") { app.kite.probe.domain.usecase.PidGrid.hex(it) }.ifEmpty { "none" })
                },
            )
        }
        h.raw("</section>")
    }

    private fun crossCheck(h: Html, list: List<CrossCheckEntry>) {
        section(h, "Cross-check with the car's own dashboard", if (list.isEmpty()) null else Status.OK, if (list.isEmpty()) "No cross-checks saved." else null)
        table(
            h, listOf("When", "Speed app OBD/GPS", "Speed car", "rpm app/car", "Coolant app / car", "Fuel app / car", "Differences"),
            list.map {
                listOf(
                    it.at.substringBefore('.').replace('T', ' '),
                    "${it.app.speedObd?.let { v -> fmt(v, 0) } ?: "—"} / ${it.app.speedGps?.let { v -> fmt(v, 0) } ?: "—"}",
                    it.car.speed, "${it.app.rpm?.let { v -> fmt(v, 0) } ?: "—"} / ${it.car.rpm?.let { v -> fmt(v, 0) } ?: "—"}",
                    "${it.app.coolantC?.let { v -> fmt(v, 0) + " °C" } ?: "—"} / ${it.car.coolantPosition ?: "—"}",
                    "${it.app.fuelPercent?.let { v -> fmt(v, 0) + " %" } ?: "—"} / ${it.car.fuelBars ?: "—"} of ${it.car.fuelBarsTotal ?: "?"}",
                    it.differenceNotes,
                )
            },
        )
        h.raw("</section>")
    }

    private fun stress(h: Html, s: StressSection?) {
        section(h, "Stress test", s?.status, s?.notes)
        if (s != null) {
            rows(
                h,
                "Ran for" to "${s.durationSec} s of ${s.plannedSec ?: "?"} s, writing to ${s.target ?: "?"}",
                "Stopped early" to (s.stoppedEarlyReason ?: "no"),
                "Cameras recorded" to s.camerasRecorded,
                "Dropped frames" to s.droppedFrames,
                "Average fps" to s.avgFps.joinToString { fmt(it, 1) },
                "Write speed MB/s" to s.writeMBps.avg?.let { "${fmt(it, 1)} average, ${fmt(s.writeMBps.min ?: 0.0, 1)} slowest" },
                "Hottest" to listOfNotNull(s.peakThermalStatus, s.batteryTempPeakC?.let { "battery ${fmt(it.toDouble(), 1)} °C" }).joinToString(", "),
                "App memory peak" to s.memoryPeakMb?.let { "$it MB" },
                "Log" to s.file,
            )
            table(h, listOf("Camera", "Size", "Frames", "Failed", "fps", "MB", "Problem"), s.cameras.map { listOf(it.id, it.size, it.frames, it.failedFrames, it.avgFps?.let { v -> fmt(v, 1) }, fmt(it.bytes / 1e6, 0), it.problem) })
        }
        h.raw("</section>")
    }

    private fun show(v: Any?): String = when (v) {
        null -> "—"
        true -> "yes"
        false -> "no"
        is String -> v.ifBlank { "—" }
        is Float -> fmt(v.toDouble(), 2)
        is Double -> fmt(v, 2)
        else -> v.toString()
    }

    private fun fmt(v: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", v)

    private class Html {
        private val sb = StringBuilder(64 * 1024)
        fun raw(s: String) = apply { sb.append(s) }
        fun text(s: String) = apply { escape(s) }
        override fun toString() = sb.toString()
        private fun escape(s: String) {
            for (c in s) {
                when (c) {
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '&' -> sb.append("&amp;")
                    '"' -> sb.append("&quot;")
                    '\n' -> sb.append("<br>")
                    else -> sb.append(c)
                }
            }
        }
    }

    private const val CSS = """
body{margin:0;font:16px/1.45 system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#f6f7f9;color:#16181d}
main{max-width:980px;margin:0 auto;padding:16px}
h1{font-size:1.5em;margin:.2em 0}h2{font-size:1.15em;margin:0 0 .5em}
section{background:#fff;border-radius:12px;padding:14px 16px;margin:14px 0;box-shadow:0 1px 3px rgba(0,0,0,.08)}
.meta{color:#5b6270;font-size:.9em}
.lights{list-style:none;padding:0;margin:0}.lights li{padding:8px 0;border-bottom:1px solid #eef0f3}
.dot{display:inline-block;min-width:4.2em;text-align:center;border-radius:999px;padding:2px 10px;margin-right:10px;color:#fff;font-weight:600;font-size:.85em}
.green{background:#2e9e5b}.amber{background:#d99a12}.red{background:#d9483b}
.why{color:#5b6270;font-size:.92em}
.st{font-size:.7em;border-radius:6px;padding:2px 8px;color:#fff;vertical-align:middle}
.st.ok{background:#2e9e5b}.st.partial{background:#d99a12}.st.failed{background:#d9483b}.st.not_run{background:#8a909c}
.notes{color:#5b6270;font-size:.92em;margin:.2em 0 .8em;padding-left:1.2em}
table{border-collapse:collapse;width:100%}
.kv th{text-align:left;font-weight:500;color:#5b6270;width:38%;padding:5px 8px 5px 0;vertical-align:top}
.kv td{padding:5px 0;border-bottom:1px solid #eef0f3}
.scroll{overflow-x:auto;margin-top:10px}
.grid th,.grid td{border-bottom:1px solid #eef0f3;padding:5px 8px;text-align:left;font-size:.88em;white-space:nowrap}
.grid th{background:#f0f2f5}
.warn{background:#fff4dc;border-left:4px solid #d99a12;padding:10px 12px;border-radius:8px}
pre{white-space:pre-wrap;font-size:.85em}
footer{color:#8a909c;font-size:.85em;text-align:center;margin:20px 0}
@media (prefers-color-scheme:dark){body{background:#121317;color:#e8e9ec}section{background:#1c1e24;box-shadow:none}
.kv td,.grid th,.grid td,.lights li{border-color:#2a2d35}.grid th{background:#23262e}.meta,.why,.notes,.kv th{color:#a3a9b5}.warn{background:#3a2f12}}
"""
}

/** summary.md: one page, the five answers and what to look at. */
object SummaryMd {
    fun render(r: ProbeReport): String = buildString {
        val a = r.answers
        val q = listOf("Tablet" to a.q1Tablet, "Cameras" to a.q2Cameras, "OBD-II" to a.q3Obd, "GPS and sensors" to a.q4GpsSensors, "Stress test" to a.q5Stress)
        append("# Kite Probe summary\n\n")
        append("Tablet: ${r.device?.manufacturer ?: "?"} ${r.device?.model ?: ""}, Android ${r.device?.android?.release ?: "?"}  \n")
        append("Created: ${r.createdAt}, app ${r.app.version}${r.app.commit?.let { " ($it)" } ?: ""}\n\n")
        append("| Question | Light | Why |\n|---|---|---|\n")
        q.forEachIndexed { i, (name, light) -> if (light != ReportAnswers.NONE) append("| $name | $light | ${(a.why.getOrNull(i) ?: "").replace("|", "/")} |\n") }
        append("\nCross-checks saved: ${r.crossCheck.size}. Problems recorded: ${r.crashes.size + r.unexpectedStops.size}.\n")
        (r.crashes + r.unexpectedStops).forEach { append("- ${it.replace("|", "/")}\n") }
        if (r.testRun.isNotEmpty()) {
            append("\nTest steps:\n")
            r.testRun.forEach { append("- ${it.replace("|", "/")}\n") }
        }
        append("\nOpen report.html for the details. The journal and problem records are in diagnostics/; raw logs in logs/, one folder per app run.\n")
    }
}
