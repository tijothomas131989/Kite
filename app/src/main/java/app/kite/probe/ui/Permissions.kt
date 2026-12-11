package app.kite.probe.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

object Perms {
    val BLUETOOTH: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()
    val LOCATION: Array<String> =
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    val CAMERA: Array<String> = arrayOf(Manifest.permission.CAMERA)

    /** Asked together once at start. */
    val STARTUP: List<String> = (LOCATION + BLUETOOTH + CAMERA).toList()

    /** So a "no" at start is not asked again until the next app start. */
    var askedThisRun = false

    fun granted(context: Context, perms: Array<String>): Boolean =
        perms.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
}

/** Shows [content] once [permissions] are granted; before that, the reason in plain words and an Allow button. */
@Composable
fun PermissionGate(permissions: Array<String>, why: String, onGranted: () -> Unit = {}, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Perms.granted(context, permissions)) }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = Perms.granted(context, permissions)
        asked = true
        if (granted) onGranted()
    }
    if (granted) {
        content()
    } else {
        Column {
            PlainText(why)
            if (asked) PlainText("Not allowed yet. If Android stops asking, allow it in Settings → Apps → Kite Probe → Permissions.", muted = true)
            BigButton("Allow") { launcher.launch(permissions) }
        }
    }
}
