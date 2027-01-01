package app.kite.probe.family

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.model.CarShare
import app.kite.probe.domain.model.DeviceFacts
import app.kite.probe.domain.model.DeviceRole
import app.kite.probe.domain.repository.CarData
import app.kite.probe.domain.usecase.CarLinkRules
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/** A paired Bluetooth device the phone can pick as its car screen. */
data class PairedDevice(val name: String, val address: String)

/** A phone asking, for the first time, to send its car. */
data class PhoneRequest(val from: String, val address: String, val car: CarShare)

/**
 * The family link (D157): the phone sends the car's details to the car screen over
 * Bluetooth, straight from one to the other. No internet, no account, no server.
 *
 * Car screen: listens while Kite runs. A new phone must be allowed once, on the
 * car's screen, while parked. Only devices already paired in Android's Bluetooth
 * settings can connect (the socket is authenticated and encrypted).
 * Phone: once its car screen is chosen, it sends by itself whenever Kite opens
 * or the car's details change.
 *
 * Settings live in prefs `link`, which is not part of backups: a link belongs to
 * these two devices.
 */
@SuppressLint("MissingPermission") // every Bluetooth call is behind allowed()
object CarLink {
    private const val PREFS = "link"
    private const val SERVICE_NAME = "Kite car link"
    private val SERVICE: UUID = UUID.fromString("6b1e2b7a-4f0c-4d8e-9a54-4b6974650001")
    private const val ASK_SECONDS = 60L

    /** What the owner chose; null until then (the guess is used). */
    var chosenRole by mutableStateOf<DeviceRole?>(null)
        private set

    /** Phone: the car screen picked. */
    var car by mutableStateOf<PairedDevice?>(null)
        private set

    /** Car screen: what happened last; phone: how the last send went. */
    var note by mutableStateOf("")
        private set
    var listening by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set

    /** Car screen: a new phone waiting for "Allow". */
    var request by mutableStateOf<PhoneRequest?>(null)
        private set

    @Volatile private var answer: Boolean? = null

    @Volatile private var waiting: CountDownLatch? = null
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var opening = false
    private var guessed: DeviceRole = DeviceRole.CAR
    private var carData: CarData? = null

    fun load(context: Context, data: CarData) {
        carData = data
        val p = prefs(context)
        chosenRole = DeviceRole.entries.firstOrNull { it.name == p.getString("role", null) }
            // Said before the link existed: "this is the car tablet".
            ?: DeviceRole.CAR.takeIf { context.getSharedPreferences(FamilyStore.PREFS, Context.MODE_PRIVATE).getBoolean("car_tablet", false) }
        car = p.getString("car_address", null)?.let { PairedDevice(p.getString("car_name", null) ?: it, it) }
        if (note.isEmpty()) note = p.getString("last", "") ?: ""
        guessed = CarLinkRules.guessRole(facts(context))
    }

    val role: DeviceRole get() = chosenRole ?: guessed

    fun chooseRole(context: Context, r: DeviceRole) {
        chosenRole = r
        prefs(context).edit().putString("role", r.name).apply()
        AppLog.i("link", "This device: ${r.label}")
        if (r == DeviceRole.CAR) startListening(context) else stopListening()
    }

    /** Whether Android lets Kite talk to paired devices (asked on Android 12 and newer). */
    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Null when Bluetooth is ready, else what to do first. */
    fun problem(context: Context): String? {
        val a = adapter(context) ?: return "This device has no Bluetooth that apps can use."
        if (!allowed(context)) return "Allow Nearby devices first."
        return if (a.isEnabled) null else "Switch Bluetooth on."
    }

    fun paired(context: Context): List<PairedDevice> =
        if (problem(context) != null) emptyList()
        else runCatching { adapter(context)?.bondedDevices.orEmpty().map { PairedDevice(it.name ?: it.address, it.address) } }
            .getOrDefault(emptyList()).sortedBy { it.name.lowercase() }

    /** Kite came to the screen: the car screen listens, the phone sends what changed. */
    fun onOpen(context: Context) {
        if (role == DeviceRole.CAR) startListening(context.applicationContext) else send(context.applicationContext, onlyIfChanged = true)
    }

    // ------------------------------------------------------------ car screen

    /**
     * Opens the link off the main thread: on a car unit Bluetooth took up to four minutes to
     * answer (field report 30 Dec 2026), and the screen stayed blank all that time.
     */
    fun startListening(context: Context) {
        val app = context.applicationContext
        if (server != null || opening) return
        opening = true
        Thread({
            try {
                open(app)
            } finally {
                opening = false
            }
        }, "kite-car-link-open").apply { isDaemon = true }.start()
    }

    private fun open(app: Context) {
        if (problem(app) != null) return
        AppLog.i("link", "Opening the Bluetooth link")
        val asked = android.os.SystemClock.elapsedRealtime()
        val socket = try {
            adapter(app)?.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE) ?: return
        } catch (e: IOException) {
            AppLog.i("link", "Cannot listen: ${e.message}")
            note = "Bluetooth would not open the link. Switch Bluetooth off and on."
            return
        } catch (e: SecurityException) {
            AppLog.i("link", "Cannot listen: ${e.message}")
            return
        }
        // Switched to "phone" while Bluetooth was answering.
        if (role != DeviceRole.CAR) {
            runCatching { socket.close() }
            return
        }
        AppLog.i("link", "Bluetooth link opened in ${android.os.SystemClock.elapsedRealtime() - asked} ms")
        server = socket
        listening = true
        Thread({ accept(app, socket) }, "kite-car-link").apply { isDaemon = true }.start()
        AppLog.i("link", "Car screen waiting for a phone")
    }

    fun stopListening() {
        runCatching { server?.close() }
        server = null
        listening = false
    }

    private fun accept(context: Context, socket: BluetoothServerSocket) {
        while (server === socket) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break // closed, or Bluetooth went off
            }
            runCatching { serve(context, client) }.onFailure { AppLog.i("link", "A phone's message failed: ${it.message}") }
            runCatching { client.close() }
        }
        if (server === socket) {
            server = null
            listening = false
        }
    }

    private fun serve(context: Context, client: BluetoothSocket) {
        val address = client.remoteDevice.address
        // A message that never arrives in full must not hold the link for ever.
        val watchdog = closeLater(client, 20)
        val message = CarLinkRules.read(client.inputStream)
        watchdog.interrupt()
        val got = CarLinkRules.decode(message)
        val why = when {
            got == null -> "The car screen could not read that. Update Kite on both."
            address in allowedPhones(context) -> {
                apply(context, got.first, got.second)
                null
            }
            Drive.isMoving() -> "The car is moving. Park, then send again."
            !ask(PhoneRequest(got.first, address, got.second)) -> "Not allowed on the car screen."
            else -> {
                prefs(context).edit().putStringSet("phones", allowedPhones(context) + address).apply()
                apply(context, got.first, got.second)
                null
            }
        }
        CarLinkRules.write(client.outputStream, CarLinkRules.answer(why))
        // Give the answer time to leave before the socket closes.
        Thread.sleep(400)
    }

    private fun closeLater(socket: BluetoothSocket, seconds: Long): Thread =
        Thread {
            try {
                Thread.sleep(seconds * 1000)
                socket.close()
            } catch (e: InterruptedException) {
                // done in time
            } catch (e: IOException) {
                // already closed
            }
        }.apply { isDaemon = true; start() }

    /** Shows the question on the car screen and waits for the answer. */
    private fun ask(r: PhoneRequest): Boolean {
        val latch = CountDownLatch(1)
        answer = null
        waiting = latch
        request = r
        latch.await(ASK_SECONDS, TimeUnit.SECONDS)
        request = null
        waiting = null
        return answer == true
    }

    /** The owner's answer to [request]. */
    fun decide(allow: Boolean) {
        answer = allow
        request = null
        waiting?.countDown()
    }

    fun allowedPhones(context: Context): Set<String> = prefs(context).getStringSet("phones", emptySet()).orEmpty().toSet()

    fun forgetPhones(context: Context) {
        prefs(context).edit().remove("phones").apply()
        say(context, "Phones forgotten. Each must be allowed again.")
    }

    private fun apply(context: Context, from: String, share: CarShare) {
        share.ownCar?.let { own -> carData?.let { data -> runCatching { runBlocking { data.saveUserCar(own) } } } }
        Drive.updateProfile(
            Drive.profile.copy(
                name = share.name,
                make = share.make,
                model = share.model,
                variant = share.variant,
                year = share.year,
                plate = share.plate,
                colourName = share.colourName,
                colourHex = share.colourHex,
                fuelType = share.fuelType,
                tankLitres = share.tankLitres,
                displacementLitres = share.displacementLitres,
                redlineRpm = share.redlineRpm,
                typicalKmPerLitre = share.typicalKmPerLitre,
                catalogueId = share.catalogueId,
            ),
        )
        AppLog.i("link", "Car details received from a phone")
        say(context, "Got your car from $from at ${now()}.")
    }

    // ------------------------------------------------------------ phone

    fun chooseCar(context: Context, device: PairedDevice?) {
        car = device
        prefs(context).edit().apply {
            if (device == null) remove("car_address").remove("car_name") else putString("car_address", device.address).putString("car_name", device.name)
            remove("sent")
        }.apply()
        if (device != null) send(context.applicationContext, onlyIfChanged = false)
    }

    private fun share(context: Context): Pair<CarShare, String> {
        val p = Drive.profile
        val own = p.catalogueId?.let { id -> carData?.let { data -> runCatching { runBlocking { data.catalogue() }.byId(id) }.getOrNull() } }
            ?.takeIf { it.addedByUser }
        val car = CarShare(
            p.name, p.make, p.model, p.variant, p.year, p.plate, p.colourName, p.colourHex,
            p.fuelType, p.tankLitres, p.displacementLitres, p.redlineRpm, p.typicalKmPerLitre, p.catalogueId, own,
        )
        val from = runCatching { adapter(context)?.name }.getOrNull() ?: Build.MODEL
        return car to CarLinkRules.encode(car, from)
    }

    /**
     * Sends the car to the linked car screen, off the main thread. With [onlyIfChanged],
     * only when the details differ from what the car screen last took.
     */
    fun send(context: Context, onlyIfChanged: Boolean) {
        val app = context.applicationContext
        val target = car ?: return
        if (role != DeviceRole.PHONE || sending) return
        sending = true
        if (!onlyIfChanged) note = "Sending to ${target.name}…"
        Thread({
            try {
                problem(app)?.let {
                    if (!onlyIfChanged) note = it
                    return@Thread
                }
                val (details, message) = share(app)
                // Nothing to say before a car is set up.
                if (details.make == null && details.model == null && details.colourHex == null) {
                    if (!onlyIfChanged) say(app, "Add your car first, in Car settings.")
                    return@Thread
                }
                if (onlyIfChanged && message.hashCode() == prefs(app).getInt("sent", 0)) return@Thread
                val why = exchange(app, target.address, message)
                if (why == null) {
                    prefs(app).edit().putInt("sent", message.hashCode()).apply()
                    say(app, "${target.name} got your car at ${now()}.")
                    AppLog.i("link", "Car details sent")
                } else {
                    AppLog.i("link", "Send failed: $why")
                    // Opening Kite away from the car is normal: stay quiet unless asked.
                    if (!onlyIfChanged) say(app, why)
                }
            } finally {
                sending = false
            }
        }, "kite-car-send").apply { isDaemon = true }.start()
    }

    /** Null when the car screen took the message; else why not. */
    private fun exchange(context: Context, address: String, message: String): String? {
        val a = adapter(context) ?: return "No Bluetooth."
        var socket: BluetoothSocket? = null
        return try {
            val s = a.getRemoteDevice(address).createRfcommSocketToServiceRecord(SERVICE)
            socket = s
            s.connect()
            // The car screen may be asking its "Allow?" question: wait that long, no more.
            val watchdog = closeLater(s, ASK_SECONDS + 15)
            CarLinkRules.write(s.outputStream, message)
            val reply = CarLinkRules.read(s.inputStream)
            watchdog.interrupt()
            CarLinkRules.readAnswer(reply)
        } catch (e: IOException) {
            "Could not reach the car screen. Is it on, near, and is Kite open on it?"
        } catch (e: SecurityException) {
            "Allow Nearby devices first."
        } catch (e: IllegalArgumentException) {
            "Choose your car screen again."
        } finally {
            runCatching { socket?.close() }
        }
    }

    // ------------------------------------------------------------ small things

    private fun say(context: Context, text: String) {
        note = text
        prefs(context).edit().putString("last", text).apply()
    }

    private fun now() = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun facts(context: Context): DeviceFacts {
        val config = context.resources.configuration
        val rotation = runCatching { context.getSystemService(WindowManager::class.java).defaultDisplay.rotation }.getOrDefault(Surface.ROTATION_0)
        val turned = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val portraitNow = config.orientation == Configuration.ORIENTATION_PORTRAIT
        val pm = context.packageManager
        return DeviceFacts(
            hasTelephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
            naturalPortrait = if (turned) !portraitNow else portraitNow,
            smallestWidthDp = config.smallestScreenWidthDp,
            isTelevision = (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION,
        )
    }
}
