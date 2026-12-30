package app.kite.probe.core

import kotlin.math.pow

/** How the speed and rpm dials are drawn. */
enum class GaugeStyle { CLASSIC, HALF, RING, DIGITAL, MINIMAL }

/** Letter shapes from the fonts every Android device has (no font files added). */
enum class FontKind { DEFAULT, SANS, SERIF, MONO }

/**
 * One dashboard theme. Colours are 0xAARRGGBB. Pure data so the contrast
 * rules can be unit-tested (DashPalettesTest).
 */
data class Palette(
    val id: String,
    val name: String,
    val blurb: String,
    val dark: Boolean,
    val background: Long,
    /** Second background colour for a top-to-bottom fade; same as [background] for flat. */
    val background2: Long,
    val card: Long,
    /** Card outline, or null for none. */
    val border: Long?,
    val text: Long,
    val muted: Long,
    val accent: Long,
    val track: Long,
    val needle: Long,
    val ok: Long,
    val warn: Long,
    val bad: Long,
    val cold: Long,
    val lampOff: Long,
    val gauge: GaugeStyle,
    val font: FontKind,
    /** Card corner radius in dp. */
    val corner: Int,
    /** Draw a soft glow under dial arcs. */
    val glow: Boolean,
) {
    /**
     * The same theme for drawing straight on a picture (a camera or the map), which
     * is mostly dark: a dark theme stays as it is; a light theme's letters turn
     * white, its accent and status colours lighter, and the outline black.
     */
    val onScene: Palette by lazy {
        if (dark) this else copy(
            dark = true,
            background = 0xFF000000, background2 = 0xFF000000,
            card = 0xFF101418, border = null,
            text = 0xFFFFFFFF, muted = 0xFFD5DCE4,
            accent = lighten(accent, 0.45), needle = lighten(needle, 0.35),
            ok = lighten(ok, 0.45), warn = lighten(warn, 0.35), bad = lighten(bad, 0.3), cold = lighten(cold, 0.4),
            track = 0xFF5A626C, lampOff = 0xFF5A626C,
        )
    }
}

/** [argb] mixed towards white by [by] (0 to 1), fully opaque. */
fun lighten(argb: Long, by: Double): Long {
    fun ch(shift: Int): Long {
        val c = (argb shr shift) and 0xFF
        return (c + ((255 - c) * by).toLong()).coerceIn(0L, 255L) shl shift
    }
    return 0xFF000000L or ch(16) or ch(8) or ch(0)
}

object DashPalettes {
    val all: List<Palette> = listOf(
        Palette(
            "midnight", "Midnight", "Calm dark blue. The default.", true,
            0xFF0E1A2B, 0xFF0A1220, 0xFF15243A, null, 0xFFF1F5FA, 0xFFA9B7C9, 0xFF6EA8FE, 0xFF243650, 0xFFFF6B3D,
            0xFF2E9E5B, 0xFFE0A526, 0xFFD9483B, 0xFF5B8DEF, 0xFF2A3648,
            GaugeStyle.CLASSIC, FontKind.DEFAULT, 16, false,
        ),
        Palette(
            "daylight", "Daylight", "Light and high contrast for bright sun.", false,
            0xFFF4F6F8, 0xFFE6EAEE, 0xFFFFFFFF, 0xFFD0D6DD, 0xFF0B0F14, 0xFF4A5562, 0xFF0B57D0, 0xFFDCE2E8, 0xFFD93025,
            0xFF137333, 0xFFB06000, 0xFFC5221F, 0xFF1967D2, 0xFFE3E7EC,
            GaugeStyle.CLASSIC, FontKind.SANS, 14, false,
        ),
        Palette(
            "racing", "Racing Red", "Carbon black with red, half-moon dials.", true,
            0xFF0B0B0C, 0xFF1A0A0A, 0xFF17171A, 0xFF3A1212, 0xFFFFFFFF, 0xFFB8B8C0, 0xFFE10600, 0xFF2A2A30, 0xFFFFD400,
            0xFF34C759, 0xFFFFB300, 0xFFFF3B30, 0xFF5AC8FA, 0xFF2A2A2E,
            GaugeStyle.HALF, FontKind.SANS, 6, false,
        ),
        Palette(
            "neon", "Neon Night", "Glowing cyan and pink rings.", true,
            0xFF05010F, 0xFF140433, 0xFF120A24, 0xFF3B1F6E, 0xFFF4F0FF, 0xFFB3A6D9, 0xFF00E5FF, 0xFF241645, 0xFFFF2BD6,
            0xFF39FF88, 0xFFFFD23F, 0xFFFF4D6D, 0xFF00E5FF, 0xFF221640,
            GaugeStyle.RING, FontKind.SANS, 20, true,
        ),
        Palette(
            "chrome", "Classic Chrome", "Cream dial face and brass, like an old car.", false,
            0xFFE9E1CF, 0xFFD9CFB8, 0xFFFBF6EA, 0xFFB89F74, 0xFF2B2118, 0xFF5E4E3C, 0xFF7A4E1E, 0xFFE4D9C2, 0xFFB3261E,
            0xFF2F6B2F, 0xFF9A5B00, 0xFFA61B1B, 0xFF2D5C8A, 0xFFE7DDC8,
            GaugeStyle.CLASSIC, FontKind.SERIF, 10, false,
        ),
        Palette(
            "amber", "Retro Amber", "Glowing amber digits, 80s style.", true,
            0xFF0A0700, 0xFF140C00, 0xFF140E02, 0xFF3D2A00, 0xFFFFB000, 0xFFC98C00, 0xFFFFB000, 0xFF2E2004, 0xFFFFD27A,
            0xFFFFB000, 0xFFFFD27A, 0xFFFF5A36, 0xFFFFC94D, 0xFF241A04,
            GaugeStyle.DIGITAL, FontKind.MONO, 4, true,
        ),
        Palette(
            "ocean", "Ocean", "Deep teal with orange needles.", true,
            0xFF021B26, 0xFF013A4A, 0xFF06303F, null, 0xFFEAFBFF, 0xFF9CC6D1, 0xFF2EC4B6, 0xFF0D4656, 0xFFFF9F1C,
            0xFF2EC4B6, 0xFFFFBF69, 0xFFFF6B6B, 0xFF7FDBFF, 0xFF0B3A48,
            GaugeStyle.HALF, FontKind.DEFAULT, 24, false,
        ),
        Palette(
            "kerala", "Kerala Green", "Paddy green and gold rings.", true,
            0xFF07160D, 0xFF0D2616, 0xFF0F2A19, 0xFF1F4A2C, 0xFFF1FFF4, 0xFFA8C9B1, 0xFF7BD389, 0xFF1C3B26, 0xFFF4D35E,
            0xFF7BD389, 0xFFF4D35E, 0xFFFF6F59, 0xFF8EC5FF, 0xFF183222,
            GaugeStyle.RING, FontKind.SANS, 18, false,
        ),
        Palette(
            "nightdrive", "Night Drive", "Dim red on black: easy on the eyes at night.", true,
            0xFF000000, 0xFF000000, 0xFF0A0505, 0xFF2A0D0B, 0xFFFF7A70, 0xFFE0554A, 0xFFFF3B30, 0xFF1E0C0A, 0xFFFF8A80,
            0xFFFF8A80, 0xFFFFB74D, 0xFFFF3B30, 0xFFFF8A80, 0xFF1A0A08,
            GaugeStyle.DIGITAL, FontKind.DEFAULT, 12, false,
        ),
        Palette(
            "mono", "Mono", "Black and white, nothing extra. Colour only for warnings.", true,
            0xFF000000, 0xFF000000, 0xFF0D0D0D, 0xFF3A3A3A, 0xFFFFFFFF, 0xFFA6A6A6, 0xFFFFFFFF, 0xFF262626, 0xFFFFFFFF,
            0xFF3DDC84, 0xFFFFC107, 0xFFFF5252, 0xFF90CAF9, 0xFF1F1F1F,
            GaugeStyle.MINIMAL, FontKind.SANS, 2, false,
        ),
    )

    val default: Palette get() = all[0]

    fun byId(id: String?): Palette = all.firstOrNull { it.id == id } ?: default

    /** WCAG relative luminance of an 0xAARRGGBB colour (alpha ignored). */
    fun luminance(argb: Long): Double {
        fun ch(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    /** WCAG contrast ratio, 1 to 21. 4.5 is the minimum for normal text. */
    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
