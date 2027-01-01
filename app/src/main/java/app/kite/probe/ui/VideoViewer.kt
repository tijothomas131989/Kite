package app.kite.probe.ui

import android.media.MediaExtractor
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kite.probe.domain.model.FileEntry
import app.kite.probe.domain.usecase.FileLibrary
import app.kite.probe.footage.FrameDecoder
import app.kite.probe.log.AppLog
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Whether a video file can be played: a recording cut off by a power loss cannot. */
private suspend fun playable(f: File): Boolean = withContext(Dispatchers.IO) {
    val ex = MediaExtractor()
    try {
        ex.setDataSource(f.path)
        FrameDecoder.videoTrack(ex) != null
    } catch (e: Exception) {
        AppLog.i("files", "Video cannot be read: ${e.javaClass.simpleName}, ${f.length()} bytes")
        false
    } finally {
        ex.release()
    }
}

/**
 * A video full screen, inside Kite: play and pause, a slider, and what else can be done with it.
 * A file that cannot be played says so, instead of a black screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoViewer(
    e: FileEntry,
    file: File,
    onClose: () -> Unit,
    onShare: () -> Unit,
    onOtherApp: () -> Unit,
    /** Null when the file cannot open in the reality view. */
    onReality: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val ok by produceState<Boolean?>(null, file) { value = playable(file) }
    var failed by remember(file) { mutableStateOf(false) }
    var player by remember(file) { mutableStateOf<VideoView?>(null) }
    var playing by remember(file) { mutableStateOf(true) }
    var atMs by remember(file) { mutableIntStateOf(0) }
    var lengthMs by remember(file) { mutableIntStateOf(0) }
    LaunchedEffect(player) {
        while (true) {
            player?.let { v -> if (lengthMs > 0) atMs = v.currentPosition.coerceIn(0, lengthMs) }
            delay(250)
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.name, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(FileLibrary.subtitle(e), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, maxLines = 1)
                }
                Button(onClick = onClose) { Text("Close") }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                when {
                    ok == null -> Text("Opening…", color = Color.White)
                    ok == false || failed -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("This video cannot be played", color = Color.White, fontSize = 18.sp, textAlign = TextAlign.Center)
                        Text(
                            if (ok == false) {
                                "The file is not complete. A recording that was cut off, for example when the car's power " +
                                    "went off, cannot be opened by any player."
                            } else {
                                "This device's video player could not play it. Another app may."
                            },
                            color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 10.dp),
                        )
                        OutlinedButton(onClick = onDelete) { Text("Delete this file", color = DashColors.bad) }
                    }
                    else -> AndroidView(
                        factory = { context ->
                            VideoView(context).apply {
                                keepScreenOn = true
                                setOnPreparedListener { mp ->
                                    lengthMs = mp.duration.coerceAtLeast(0)
                                    start()
                                }
                                setOnCompletionListener { playing = false }
                                setOnErrorListener { _, what, extra ->
                                    AppLog.i("files", "Video player error $what/$extra")
                                    failed = true
                                    true
                                }
                                setVideoPath(file.path)
                                player = this
                            }
                        },
                        // Sized by the video itself, so it keeps its shape in the middle.
                        onRelease = { it.stopPlayback() },
                    )
                }
            }
            if (ok == true && !failed) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            val v = player ?: return@Button
                            if (playing) v.pause() else v.start()
                            playing = !playing
                        },
                    ) { Text(if (playing) "Pause" else "Play") }
                    Slider(
                        value = if (lengthMs > 0) atMs.toFloat() / lengthMs else 0f,
                        onValueChange = {
                            atMs = (it * lengthMs).toInt()
                            player?.seekTo(atMs)
                        },
                        enabled = lengthMs > 0,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    Text("${time(atMs)} / ${time(lengthMs)}", color = Color.White, fontSize = 13.sp)
                }
            }
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onReality != null && ok == true) Button(onClick = onReality) { Text("Open in reality view") }
                OutlinedButton(onClick = onShare) { Text("Share", color = Color.White) }
                OutlinedButton(onClick = onOtherApp) { Text("Another app", color = Color.White) }
            }
        }
    }
}

private fun time(ms: Int): String = "%d:%02d".format(Locale.ROOT, ms / 60_000, ms / 1000 % 60)
