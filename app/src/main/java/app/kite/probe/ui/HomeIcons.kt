package app.kite.probe.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The icons Home draws straight on the screen, in the theme's colour. Most path
 * data is from Google's Material Design icons (Apache-2.0); the engine, OBD
 * socket, range and fisheye shapes are Kite's own.
 */
object HomeIcons {
    private fun icon(name: String, path: String, fill: PathFillType = PathFillType.NonZero): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black), pathFillType = fill)
            .build()

    /** The "check engine" outline. Kite's own shape. */
    val Engine: ImageVector by lazy {
        icon("engine", "M7,4h8v2h-3v2h3l3,3h2V9h3v10h-3v-2h-2l-3,3H9l-3,-3H4v-3H3v3H1V9h2v3h1V9h4V6h-1z")
    }
    val Fuel: ImageVector by lazy {
        icon(
            "fuel",
            "m19.77,7.23 0.01,-0.01 -3.72,-3.72L15,4.56l2.11,2.11c-0.94,0.36 -1.61,1.26 -1.61,2.33 0,1.38 1.12,2.5 2.5,2.5 0.36,0 0.69,-0.08 1,-0.21v7.21c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1V14c0,-1.1 -0.9,-2 -2,-2h-1V5c0,-1.1 -0.9,-2 -2,-2H6c-1.1,0 -2,0.9 -2,2v16h10v-7.5h1.5v5c0,1.38 1.12,2.5 2.5,2.5s2.5,-1.12 2.5,-2.5V9c0,-0.69 -0.28,-1.32 -0.73,-1.77zM12,10H6V5h6v5zM18,10c-0.55,0 -1,-0.45 -1,-1s0.45,-1 1,-1 1,0.45 1,1 -0.45,1 -1,1z",
        )
    }
    val Thermometer: ImageVector by lazy {
        icon("thermostat", "M15,13V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v8c-1.21,0.91 -2,2.37 -2,4 0,2.76 2.24,5 5,5s5,-2.24 5,-5c0,-1.63 -0.79,-3.09 -2,-4zM11,11V5c0,-0.55 0.45,-1 1,-1s1,0.45 1,1v1h-1v1h1v2h-1v1h1v1h-2z")
    }
    val DeviceHeat: ImageVector by lazy {
        icon("device_thermostat", "M15,13V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v8c-1.21,0.91 -2,2.37 -2,4 0,2.76 2.24,5 5,5s5,-2.24 5,-5c0,-1.63 -0.79,-3.09 -2,-4zM11,5c0,-0.55 0.45,-1 1,-1s1,0.45 1,1h-1v1h1v2h-1v1h1v2h-2V5z")
    }
    val Route: ImageVector by lazy {
        icon("route", "M19,15.18V7c0,-2.21 -1.79,-4 -4,-4s-4,1.79 -4,4v10c0,1.1 -0.9,2 -2,2s-2,-0.9 -2,-2V8.82C8.16,8.4 9,7.3 9,6c0,-1.66 -1.34,-3 -3,-3S3,4.34 3,6c0,1.3 0.84,2.4 2,2.82V17c0,2.21 1.79,4 4,4s4,-1.79 4,-4V7c0,-1.1 0.9,-2 2,-2s2,0.9 2,2v8.18c-1.16,0.41 -2,1.51 -2,2.82 0,1.66 1.34,3 3,3s3,-1.34 3,-3c0,-1.3 -0.84,-2.4 -2,-2.82z")
    }
    val Battery: ImageVector by lazy {
        icon("battery_charging_full", "M15.67,4H14V2h-4v2H8.33C7.6,4 7,4.6 7,5.33v15.33C7,21.4 7.6,22 8.33,22h7.33c0.74,0 1.34,-0.6 1.34,-1.33V5.33C17,4.6 16.4,4 15.67,4zM11,20v-5.5H9L13,7v5.5h2L11,20z")
    }
    val Motion: ImageVector by lazy { icon("show_chart", "m3.5,18.49 6,-6.01 4,4L22,6.92l-1.41,-1.41 -7.09,7.97 -4,-4L2,16.99z") }
    val Camera: ImageVector by lazy {
        icon(
            "photo_camera",
            "M9,2 7.17,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2h-3.17L15,2H9zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zM15.2,12a3.2,3.2 0,1 1,-6.4 0a3.2,3.2 0,1 1,6.4 0z",
        )
    }
    val Warning: ImageVector by lazy { icon("warning", "M1,21h22L12,2 1,21zM13,18h-2v-2h2v2zM13,14h-2v-4h2v4z") }
    val Map: ImageVector by lazy {
        icon("map", "m20.5,3 -0.16,0.03L15,5.1 9,3 3.36,4.9c-0.21,0.07 -0.36,0.25 -0.36,0.48V20.5c0,0.28 0.22,0.5 0.5,0.5l0.16,-0.03L9,18.9l6,2.1 5.64,-1.9c0.21,-0.07 0.36,-0.25 0.36,-0.48V3.5c0,-0.28 -0.22,-0.5 -0.5,-0.5zM15,19l-6,-2.11V5l6,2.11V19z")
    }
    /** A fisheye lens. Kite's own shape. */
    val Fisheye: ImageVector by lazy {
        icon(
            "fisheye",
            "M12,2a10,10 0,1 0,0.01 0zM12,4a8,8 0,1 1,-0.01 0zM12,7.5a4.5,4.5 0,1 0,0.01 0zM10.4,9.4a1.4,1.4 0,1 1,-0.01 0z",
            PathFillType.EvenOdd,
        )
    }
    val Grid: ImageVector by lazy {
        icon("grid_on", "M20,2H4c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM8,20H4v-4h4v4zM8,14H4v-4h4v4zM8,8H4V4h4v4zM14,20h-4v-4h4v4zM14,14h-4v-4h4v4zM14,8h-4V4h4v4zM20,20h-4v-4h4v4zM20,14h-4v-4h4v4zM20,8h-4V4h4v4z")
    }
    val Dials: ImageVector by lazy {
        icon("speed", "m20.38,8.57 -1.23,1.85a8,8 0,0 1,-0.22 7.58H5.07A8,8 0,0 1,15.58 6.85l1.85,-1.23A10,10 0,0 0,3.35 19a2,2 0,0 0,1.72 1h13.85a2,2 0,0 0,1.74 -1,10 10,0 0,0 -0.27,-10.44zM10.59,15.41a2,2 0,0 0,2.83 0l5.66,-8.49 -8.49,5.66a2,2 0,0 0,0 2.83z")
    }
    val Car: ImageVector by lazy {
        icon("directions_car", "M18.92,6.01C18.72,5.42 18.16,5 17.5,5h-11c-0.66,0 -1.21,0.42 -1.42,1.01L3,12v8c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-1h12v1c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-8l-2.08,-5.99zM6.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,13 6.5,13s1.5,0.67 1.5,1.5S7.33,16 6.5,16zM17.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM5,11l1.5,-4.5h11L19,11H5z")
    }
    val GoTo: ImageVector by lazy { icon("near_me", "M21,3 3,10.53v0.98l6.84,2.65L12.48,21h0.98L21,3z") }
    val Apps: ImageVector by lazy { icon("apps", "M4,8h4V4H4v4zM10,20h4v-4h-4v4zM4,20h4v-4H4v4zM4,14h4v-4H4v4zM10,14h4v-4h-4v4zM16,4v4h4V4h-4zM10,8h4V4h-4v4zM16,14h4v-4h-4v4zM16,20h4v-4h-4v4z") }
    val Left: ImageVector by lazy { icon("chevron_left", "M15.41,7.41 14,6l-6,6 6,6 1.41,-1.41L10.83,12z") }
    val Right: ImageVector by lazy { icon("chevron_right", "M10,6 8.59,7.41 13.17,12l-4.58,4.59L10,18l6,-6z") }
    val Gps: ImageVector by lazy {
        icon("gps_fixed", "M12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zM20.94,11c-0.46,-4.17 -3.77,-7.48 -7.94,-7.94V1h-2v2.06C6.83,3.52 3.52,6.83 3.06,11H1v2h2.06c0.46,4.17 3.77,7.48 7.94,7.94V23h2v-2.06c4.17,-0.46 7.48,-3.77 7.94,-7.94H23v-2h-2.06zM12,19c-3.87,0 -7,-3.13 -7,-7s3.13,-7 7,-7 7,3.13 7,7 -3.13,7 -7,7z")
    }
    val GpsOff: ImageVector by lazy {
        icon("gps_off", "M20.94,11c-0.46,-4.17 -3.77,-7.48 -7.94,-7.94V1h-2v2.06c-1.13,0.12 -2.19,0.46 -3.16,0.97l1.5,1.5C10.16,5.19 11.06,5 12,5c3.87,0 7,3.13 7,7 0,0.94 -0.19,1.84 -0.52,2.65l1.5,1.5c0.5,-0.96 0.84,-2.02 0.97,-3.15H23v-2h-2.06zM3,4.27l2.04,2.04C3.97,7.62 3.25,9.23 3.06,11H1v2h2.06c0.46,4.17 3.77,7.48 7.94,7.94V23h2v-2.06c1.77,-0.2 3.38,-0.91 4.69,-1.98L19.73,21 21,19.73 4.27,3 3,4.27zM16.27,17.54C15.09,18.45 13.61,19 12,19c-3.87,0 -7,-3.13 -7,-7 0,-1.61 0.55,-3.09 1.46,-4.27l9.81,9.81z")
    }
    val Heading: ImageVector by lazy { icon("navigation", "M12,2 4.5,20.29l0.71,0.71L12,18l6.79,3 0.71,-0.71z") }
    /** The car's OBD socket. Kite's own shape. */
    val Obd: ImageVector by lazy {
        icon(
            "obd",
            "M2,7h20l-2.4,10H4.4zM6,9.5v2h2v-2zM9,9.5v2h2v-2zM13,9.5v2h2v-2zM16,9.5v2h2v-2zM7,13v2h2v-2zM11,13v2h2v-2zM15,13v2h2v-2z",
            PathFillType.EvenOdd,
        )
    }
    val Record: ImageVector by lazy { icon("fiber_manual_record", "M20,12a8,8 0,1 1,-16 0a8,8 0,1 1,16 0z") }
    val NotRecording: ImageVector by lazy {
        icon("radio_button_unchecked", "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.42,0 -8,-3.58 -8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8z")
    }
    /** How far the fuel reaches. Kite's own shape. */
    val Range: ImageVector by lazy { icon("range", "M2,4h2v16H2zM20,4h2v16h-2zM6,12l4,-4v3h4V8l4,4 -4,4v-3h-4v3z") }
    val Odometer: ImageVector by lazy {
        icon("odometer", "M20,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2zM20,18H4V6h16v12zM6,9h3v6H6zM10.5,9h3v6h-3zM15,9h3v6h-3z")
    }
}
