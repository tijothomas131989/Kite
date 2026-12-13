package app.kite.probe.core

import java.util.Locale

/**
 * Can Kite reach the car's cameras, and by which road? Car head units with
 * AHD cameras often keep them away from normal apps: the maker's own 360 app
 * reads them through a private service. The Probe tries every road a normal
 * app has, in order, and says which one works (D40, docs/CAMERA-ACCESS.md).
 */
enum class AccessRoad(val id: String, val title: String) {
    DIRECT("direct", "Direct: Android shows the cameras"),
    HIDDEN("hidden-ids", "Hidden: cameras answer but are not listed"),
    USB("usb", "USB camera"),
    SCREEN("screen-capture", "Screen capture of the maker's camera app"),
    TRY_SCREEN("try-screen-capture", "Not yet: try the screen capture test"),
    NONE("none", "No way found yet"),
}

object CameraAccess {
    private val appWords = Regex(
        "(360|avm|ahd|cvbs|dvr|camera|cam\\b|reverse|backcar|back_car|rearview|rear.?view|birdview|bird.?view|panoram|aroundview|around.?view|surround|parking|tvin|carcam)",
        RegexOption.IGNORE_CASE,
    )
    private val propWords = Regex(
        "(camera|avm|ahd|cvbs|360|tvin|reverse|backcar|back_car|dvr|carcam|video|v4l|vin\\.|decoder|tp2825|tp2850|tp9950|tw99|nvp61|rn6752|pr2000)",
        RegexOption.IGNORE_CASE,
    )
    /** Never put these in a report: device identity, accounts and radio details. */
    private val propNever = Regex(
        "(serial|imei|meid|iccid|imsi|mac|bt\\.addr|bdaddr|wifi|wlan|ssid|gsm|phone|account|password|token|key|vin_code|android_id|fingerprint|uuid)",
        RegexOption.IGNORE_CASE,
    )

    /** A launcher app that looks like the maker's camera or 360 app. */
    fun looksLikeCameraApp(packageName: String, label: String): Boolean =
        appWords.containsMatchIn(packageName) || appWords.containsMatchIn(label)

    /** A system property worth reporting (camera, AHD decoder, 360, reverse gear). */
    fun interestingProp(key: String): Boolean = propWords.containsMatchIn(key) && !propNever.containsMatchIn(key)

    /**
     * Parses `getprop` output lines like `[ro.board.platform]: [mt6771]` into the
     * interesting ones only, values cut to 120 characters, at most [max] entries.
     */
    fun parseProps(lines: List<String>, max: Int = 80): Map<String, String> {
        val out = sortedMapOf<String, String>()
        for (line in lines) {
            val m = PROP_LINE.matchEntire(line.trim()) ?: continue
            val key = m.groupValues[1]
            val value = m.groupValues[2]
            if (value.isEmpty() || !interestingProp(key)) continue
            out[key] = value.take(120)
            if (out.size >= max) break
        }
        return out
    }

    private val PROP_LINE = Regex("^\\[([^\\]]+)\\]: \\[(.*)\\]$")

    /** Camera ids worth asking for that Android did not list: 0..15 and the vendor style 100..103. */
    fun candidateIds(listed: Collection<String>): List<String> =
        ((0..15).map { it.toString() } + (100..103).map { it.toString() }).filter { it !in listed }

    /**
     * Screen capture counts as working at 10 frames a second or more with a
     * picture that is not all black (a protected or blank layer captures as black).
     */
    fun screenCaptureWorks(fps: Double?, meanLuma: Double?): Boolean =
        fps != null && fps >= 10.0 && meanLuma != null && meanLuma > 8.0

    /** Which road to use, from what the Probe found. Earlier roads win: they give the real camera picture. */
    fun road(
        listedCameras: Int,
        hiddenCameras: Int,
        usbVideo: Boolean,
        screenFps: Double?,
        screenLuma: Double?,
    ): AccessRoad = when {
        listedCameras > 0 -> AccessRoad.DIRECT
        hiddenCameras > 0 -> AccessRoad.HIDDEN
        usbVideo -> AccessRoad.USB
        screenCaptureWorks(screenFps, screenLuma) -> AccessRoad.SCREEN
        screenFps == null -> AccessRoad.TRY_SCREEN
        else -> AccessRoad.NONE
    }

    /** What to do next, in plain words. */
    fun advice(road: AccessRoad, listedCameras: Int, cameraApps: Int): String = when (road) {
        AccessRoad.DIRECT -> "Android shows $listedCameras camera(s). Take a still from every camera: if the pictures show the car's cameras, the app can record them directly at full quality."
        AccessRoad.HIDDEN -> "Some cameras answer although Android does not list them. Take a still from every camera to see if they are the car's cameras."
        AccessRoad.USB -> "A USB video camera is attached. The app can use it; the AHD cameras themselves are not reachable."
        AccessRoad.SCREEN -> "The car cameras are not open to apps, but the app can record the maker's camera screen. Quality is limited to the screen size and what that app shows."
        AccessRoad.TRY_SCREEN -> if (cameraApps > 0) {
            "No camera is open to apps. Run the screen capture test: it records the screen while the maker's 360 app shows the cameras."
        } else {
            "No camera is open to apps and no camera app was found. Open the maker's 360 view by its button, then run the screen capture test."
        }
        AccessRoad.NONE -> "No road found. Options: a USB camera, the phone as a camera (later release), or asking the maker for camera access."
    }

    /** Average brightness 0..255 of an RGBA buffer, sampling every [step]th pixel. No allocation. */
    fun meanLuma(rgba: ByteArray, width: Int, height: Int, rowStride: Int, step: Int = 16): Double? {
        if (width <= 0 || height <= 0) return null
        var sum = 0L
        var n = 0L
        var y = 0
        while (y < height) {
            var x = 0
            val row = y * rowStride
            while (x < width) {
                val i = row + x * 4
                if (i + 2 >= rgba.size) break
                val r = rgba[i].toInt() and 0xFF
                val g = rgba[i + 1].toInt() and 0xFF
                val b = rgba[i + 2].toInt() and 0xFF
                sum += (299 * r + 587 * g + 114 * b) / 1000
                n++
                x += step
            }
            y += step
        }
        return if (n == 0L) null else sum.toDouble() / n
    }

    fun fps(frames: Long, seconds: Double): Double? = if (seconds <= 0.0) null else frames / seconds

    fun fmt(v: Double?): String = v?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "—"
}
