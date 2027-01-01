package app.kite.probe.ui

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.BuildConfig
import app.kite.probe.core.DashPalettes
import app.kite.probe.core.Expense
import app.kite.probe.core.ExpenseKind
import app.kite.probe.core.PaperKind
import app.kite.probe.log.AppLog
import app.kite.probe.obd.ObdManager
import app.kite.probe.profile.ProfileStore
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import app.kite.probe.trip.PapersStore
import java.time.LocalDate

/**
 * Store screenshots from the real app (D41). Debug builds only: CI starts the
 * app on an emulator with extras, for example
 * `--ez shot_seed true --es shot_screen PAPERS --ei shot_theme 2`, and takes
 * a screenshot. Seeding adds sample papers and expenses, skips the welcome
 * screen and starts the demo car. Release builds ignore all of this, and R8
 * removes it because BuildConfig.DEBUG is false.
 */
object ScreenshotHook {
    /** Back stack to open, e.g. "DASHBOARD,PAPERS". Read once by ProbeApp. */
    var requestedStack: String? by mutableStateOf(null)

    /** A Home detail card to open (plan 3.4), e.g. "ENGINE". Read once by the tablet Home. */
    var requestedCard: String? by mutableStateOf(null)

    /** Reality view (D86): seconds into the open video to show, then pause. Read once by RealityScreen. */
    var realityAt: Float? by mutableStateOf(null)

    /** Reality view (D89): true opens it full screen, false leaves full screen. Read once. */
    var realityFull: Boolean? by mutableStateOf(null)

    /** Camera alignment (D168): true opens its editor over the reality view. Read once. */
    var alignEditor: Boolean? by mutableStateOf(null)

    /** OBD wizard (plan 2.6): "usb" or "bluetooth" picks the adapter type for a screenshot. Read once. */
    var obdWay: String? = null

    fun take(context: Context, intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        intent.getStringExtra("shot_welcome")?.let { if (it == "reset") WelcomeStore.reset(context) }
        if (intent.getBooleanExtra("shot_seed", false)) seed(context)
        val theme = intent.getIntExtra("shot_theme", -1)
        if (theme in DashPalettes.all.indices) ThemeStore.choose(context, DashPalettes.all[theme])
        intent.getStringExtra("shot_screen")?.let { s ->
            if (runCatching { Screen.valueOf(s) }.isSuccess) {
                requestedStack = if (s == Screen.DASHBOARD.name) s else "${Screen.DASHBOARD.name},$s"
            }
        }
        requestedCard = intent.getStringExtra("shot_card")
        if (intent.extras?.keySet()?.any { it.startsWith("shot_") } == true) app.kite.probe.drive.DriveSettings.forgetViewFallback()
        // Which view Home shows, e.g. "CAMERAS": the camera views have their own layout to check.
        intent.getStringExtra("shot_home_view")?.let {
            app.kite.probe.drive.DriveSettings.load(context)
            app.kite.probe.drive.DriveSettings.updateHomeView(it)
        }
        // Reality view: CI copies the development clip into files/ (tools/shots.sh), then opens it here.
        intent.getStringExtra("shot_footage")?.let { name ->
            val f = java.io.File(context.filesDir, name)
            if (f.isFile) app.kite.probe.footage.RealityState.open(android.net.Uri.fromFile(f), f.name)
            else AppLog.i("shot", "No footage file at files/$name")
        }
        // Footage check (D95): the device's own video path on a file in files/, logged under "motioncheck".
        intent.getStringExtra("motion_check")?.let { name -> app.kite.probe.footage.MotionCheck.start(context, java.io.File(context.filesDir, name)) }
        // World check (D102): the whole world path (movement, depth model, splats, store, pick), logged under "worldcheck".
        intent.getStringExtra("world_check")?.let { name -> app.kite.probe.footage.WorldCheck.start(context, java.io.File(context.filesDir, name)) }
        // Recorder check (tools/diag_check.sh): make trouble on purpose, or press "Run all".
        intent.getStringExtra("diag_test")?.let { what -> diagTest(context, what) }
        if (intent.hasExtra("shot_reality_at")) realityAt = intent.getFloatExtra("shot_reality_at", 0f)
        if (intent.hasExtra("shot_reality_scale")) RealityGl.maxQuality = intent.getFloatExtra("shot_reality_scale", 1f).coerceIn(0.2f, 1f)
        realityFull = if (intent.hasExtra("shot_reality_full")) intent.getBooleanExtra("shot_reality_full", false) else null
        alignEditor = if (intent.hasExtra("shot_align")) intent.getBooleanExtra("shot_align", false) else null
        obdWay = intent.getStringExtra("shot_obd")
        AppLog.i("shot", "Screenshot extras taken")
    }

    private fun diagTest(context: Context, what: String) {
        AppLog.i("shot", "Recorder check: $what")
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        when (what) {
            "freeze" -> main.postDelayed({ Thread.sleep(9_000) }, 6_000)
            "crash" -> main.postDelayed({ error("diagnostics test crash") }, 6_000)
            "run_all" -> {
                requestedStack = "DASHBOARD,SETTINGS,CAR_CHECK"
                main.postDelayed({ (context.applicationContext as app.kite.probe.KiteApp).container.carTests.start(app.kite.probe.domain.model.ReportChoices()) }, 3_000)
            }
        }
    }

    private fun seed(context: Context) {
        WelcomeStore.finish(context)
        app.kite.probe.drive.DriveSettings.load(context)
        app.kite.probe.drive.DriveSettings.finishSetup()
        val today = LocalDate.now()
        if (PapersStore.dates.values.all { it == null }) {
            PapersStore.set(context, PaperKind.PUC, today.plusDays(9))
            PapersStore.set(context, PaperKind.INSURANCE, today.plusDays(47))
            PapersStore.set(context, PaperKind.SERVICE, today.plusDays(120))
            PapersStore.set(context, PaperKind.RC, today.plusYears(11))
            PapersStore.set(context, PaperKind.LICENCE, today.plusYears(6))
            PapersStore.set(context, PaperKind.FASTAG, today.minusDays(2))
        }
        if (ExpensesStore.all.isEmpty()) {
            fun d(days: Long) = today.minusDays(days).toString()
            val sample = listOf(
                Expense(1, d(40), ExpenseKind.FUEL, 2600.0, litres = 25.0, odometerKm = 41250.0, fullTank = true, place = "Kochi"),
                Expense(2, d(31), ExpenseKind.TOLL, 135.0, place = "Paliyekkara Toll Plaza"),
                Expense(3, d(26), ExpenseKind.WASH, 300.0),
                Expense(4, d(18), ExpenseKind.FUEL, 2080.0, litres = 20.0, odometerKm = 41660.0, fullTank = true, place = "Thrissur"),
                Expense(5, d(12), ExpenseKind.SERVICE, 4850.0, place = "Authorised service centre"),
                Expense(6, d(9), ExpenseKind.TOLL, 135.0, place = "Paliyekkara Toll Plaza"),
                Expense(7, d(5), ExpenseKind.PARKING, 40.0),
                Expense(8, d(2), ExpenseKind.FUEL, 1976.0, litres = 19.0, odometerKm = 42040.0, fullTank = true, place = "Kochi"),
            )
            sample.forEach { ExpensesStore.add(context, it) }
        }
        if (app.kite.probe.family.FamilyStore.members.isEmpty()) {
            // A sample family for the Connect to family shot (D71).
            app.kite.probe.family.CarLink.chooseRole(context, app.kite.probe.domain.model.DeviceRole.CAR)
            app.kite.probe.family.FamilyStore.save(context, app.kite.probe.domain.model.FamilyMember("s1", "Thomas", "owner", app.kite.probe.domain.model.DeviceKind.PHONE))
            app.kite.probe.family.FamilyStore.save(context, app.kite.probe.domain.model.FamilyMember("s2", "Anu", "daughter", app.kite.probe.domain.model.DeviceKind.TABLET))
        }
        if (Drive.profile.plate == null && Drive.profile.make == null) {
            // A sample car for the Car settings shot (plan 4.4–4.5): plate with its RTO, picked from the list.
            Drive.updateProfile(
                Drive.profile.copy(
                    plate = "KL 05 AB 1234",
                    make = "Maruti Suzuki",
                    model = "Swift",
                    variant = "ZXi+ 1.2L Z-Series MT",
                    catalogueId = "IN_MARUTI_SUZUKI_SWIFT_ZXI_1_2L_Z_SERIES_MT_2025",
                    tankLitres = 37.0,
                    typicalKmPerLitre = 24.8,
                    colourName = "Luster Blue",
                    colourHex = "#2D5DA8",
                ),
            )
        }
        if (ProfileStore.profile.district.isBlank()) {
            // Kottayam district, so Car settings lists its RTO codes (D64).
            ProfileStore.save(context, ProfileStore.profile.copy(country = "IN", state = "KL", district = "Kottayam", city = "Kottayam"))
        }
        ObdManager.connectDemo(context)
    }
}
