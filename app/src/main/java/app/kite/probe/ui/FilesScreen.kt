package app.kite.probe.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import app.kite.probe.core.CarPapers
import app.kite.probe.core.HealthVerdict
import app.kite.probe.core.PaperKind
import app.kite.probe.domain.model.FileCategory
import app.kite.probe.domain.model.FileEntry
import app.kite.probe.domain.model.FileGroup
import app.kite.probe.domain.model.FileKind
import app.kite.probe.domain.usecase.FileLibrary
import app.kite.probe.files.FileStore
import app.kite.probe.files.Thumbs
import app.kite.probe.footage.RealityState
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import app.kite.probe.trip.PapersStore
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * The Files page (D86): the car's papers (RC book, licence, insurance, PUC, FASTag, service),
 * health reports and recordings, searchable, in one place. Files come from the photo picker
 * (no storage permission needed), the file picker or the camera, and are copied into Kite's
 * private storage. The reality view (development) opens from here with the file picker.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(onBack: () -> Unit, onReality: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pal = LocalPalette.current
    LaunchedEffect(Unit) { FileStore.load(context) }

    var query by rememberSaveable { mutableStateOf("") }
    var groupSlug by rememberSaveable { mutableStateOf<String?>(null) }
    var categorySlug by rememberSaveable { mutableStateOf<String?>(null) }
    val group = groupSlug?.let { g -> FileGroup.entries.firstOrNull { it.name == g } }
    val category = categorySlug?.let { FileCategory.ofSlug(it) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Where the next picked files go; null asks first.
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var askWhat by remember { mutableStateOf(false) }
    var askSource by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<FileEntry?>(null) }
    var renaming by remember { mutableStateOf<FileEntry?>(null) }
    var moving by remember { mutableStateOf<FileEntry?>(null) }
    var deleting by remember { mutableStateOf<FileEntry?>(null) }
    var viewing by remember { mutableStateOf<FileEntry?>(null) }

    fun addAll(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val cat = target?.let { FileCategory.ofSlug(it) }
        busy = true
        scope.launch {
            var ok = 0
            var last: String? = null
            for (u in uris) {
                when (val r = FileStore.add(context, u, cat)) {
                    is FileStore.Added.Ok -> ok++
                    is FileStore.Added.Failed -> last = r.why
                }
            }
            busy = false
            val where = cat?.label ?: "Files"
            message = when {
                ok > 0 && last == null -> "Added $ok file${if (ok == 1) "" else "s"} to $where."
                ok > 0 -> "Added $ok to $where. $last"
                else -> last ?: "Nothing was added."
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK)) { addAll(it) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addAll(it) }
    var captureFile by remember { mutableStateOf<File?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = captureFile
        if (ok && f != null && f.length() > 0) {
            val stamp = LocalDate.now().format(DateTimeFormatter.ofPattern("d MMM yyyy"))
            val cat = target?.let { FileCategory.ofSlug(it) }
            busy = true
            scope.launch {
                val r = FileStore.add(context, FileStore.uriOf(context, f), cat, nameHint = "${cat?.label ?: "Photo"} $stamp.jpg")
                f.delete()
                busy = false
                message = when (r) {
                    is FileStore.Added.Ok -> "Photo added to ${r.entry.category.label}."
                    is FileStore.Added.Failed -> r.why
                }
            }
        }
    }
    fun openCamera() {
        val (f, uri) = FileStore.captureTarget(context)
        captureFile = f
        camera.launchSafely(context, uri, "taking a photo")
    }
    val cameraPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        AppLog.i("perm", "Camera for Files ${if (granted) "allowed" else "refused"}")
        if (granted) openCamera() else message = "Kite needs the camera to take a photo of a paper. You can still add one from the gallery."
    }
    val realityPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: "Video"
            RealityState.open(uri, FileLibrary.cleanName(name, "Video"))
            onReality()
        }
    }

    fun startAdd(cat: FileCategory?) {
        target = cat?.slug
        if (cat == null) askWhat = true else askSource = true
    }

    val all = FileStore.all
    val results = remember(all, query, group, category) { FileLibrary.search(all, query, group, category) }
    val counts = remember(all) { FileLibrary.counts(all) }
    val searching = query.isNotBlank()

    Page(title = "Files", onBack = onBack, maxWidth = 1100.dp) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search files", maxLines = 1) },
                    leadingIcon = { Icon(KiteIcons.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("Clear") }
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Button(onClick = { startAdd(category) }, enabled = !busy, modifier = Modifier.heightIn(min = 52.dp)) {
                    Icon(KiteIcons.Upload, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (busy) "Adding…" else "Add")
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = group == null && category == null,
                    onClick = { groupSlug = null; categorySlug = null },
                    label = { Text("All · ${all.size}") },
                )
                FileGroup.entries.forEach { g ->
                    val n = all.count { it.category.group == g }
                    FilterChip(
                        selected = group == g && category == null,
                        onClick = { groupSlug = g.name; categorySlug = null },
                        label = { Text("${g.title} · $n") },
                    )
                }
            }
        }
        message?.let { m ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = pal.card.c()), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(m, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
                        TextButton(onClick = { message = null }) { Text("OK") }
                    }
                }
            }
        }

        // One shelf open: its name, an Add button and its files.
        if (category != null) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    TextButton(onClick = { categorySlug = null }) { Text("‹ All papers") }
                    Text(category.label, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { startAdd(category) }, enabled = !busy) { Text("Add") }
                }
                paperKind(category)?.let { DueLine(it) }
            }
            fileRows(results, empty = "No ${category.label.lowercase()} yet. Tap Add to take a photo of it or pick a PDF.", onOpen = { openOrView(context, it) { e -> viewing = e } }, onMenu = { menuFor = it })
            return@Page
        }

        if (searching) {
            item { SectionTitle("${results.size} found") }
            fileRows(results, empty = "Nothing matches \"$query\". Try a shorter word, like \"insurance\" or \"dl\".", onOpen = { openOrView(context, it) { e -> viewing = e } }, onMenu = { menuFor = it })
            return@Page
        }

        if (group == null || group == FileGroup.PAPERS) {
            item {
                SectionTitle("Car papers")
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val cols = when {
                        maxWidth >= 900.dp -> 4
                        maxWidth >= 560.dp -> 3
                        else -> 2
                    }
                    val gap = 10.dp
                    // 1 dp spare: rounding to whole pixels must not push the last card to the next row.
                    val tileW = (maxWidth - gap * (cols - 1)) / cols - 1.dp
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.padding(top = 4.dp)) {
                        FileCategory.of(FileGroup.PAPERS).forEach { c ->
                            PaperTile(c, counts[c] ?: 0, Modifier.width(tileW)) {
                                if ((counts[c] ?: 0) == 0) startAdd(c) else categorySlug = c.slug
                            }
                        }
                    }
                }
            }
            if (group == FileGroup.PAPERS) {
                item { SectionTitle("All papers") }
                fileRows(results, empty = "No papers yet. Tap a card above to add one.", onOpen = { openOrView(context, it) { e -> viewing = e } }, onMenu = { menuFor = it })
            }
        }

        if (group == null || group == FileGroup.HEALTH) {
            val health = if (group == null) results.filter { it.category.group == FileGroup.HEALTH } else results
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(1f)) { SectionTitle("Health reports") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val h = Health.now()
                            FileStore.addHealthReport(context, HealthVerdict.shareText(Drive.profile.name, h.verdict, h.codes, h.monitors, h.readings))
                            message = "Today's health report saved."
                        }
                    }, modifier = Modifier.padding(top = 10.dp)) { Text("Save today's report") }
                }
            }
            fileRows(health.take(if (group == null) PREVIEW else Int.MAX_VALUE), empty = "No reports yet. Save one from today's check, or add a workshop report.", onOpen = { openOrView(context, it) { e -> viewing = e } }, onMenu = { menuFor = it })
            if (group == null && health.size > PREVIEW) item { TextButton(onClick = { groupSlug = FileGroup.HEALTH.name }) { Text("All ${health.size} reports ›") } }
        }

        if (group == null || group == FileGroup.RECORDINGS) {
            val recs = if (group == null) results.filter { it.category.group == FileGroup.RECORDINGS } else results
            item { SectionTitle("Recordings") }
            item {
                RealityCard {
                    realityPick.launchSafely(context, arrayOf("video/*"), "choosing a video")
                }
            }
            fileRows(
                recs.take(if (group == null) PREVIEW else Int.MAX_VALUE),
                empty = "No recordings yet. Camera recordings appear here, and you can add videos from the gallery.",
                onOpen = { openOrView(context, it) { e -> viewing = e } },
                onMenu = { menuFor = it },
            )
            if (group == null && recs.size > PREVIEW) item { TextButton(onClick = { groupSlug = FileGroup.RECORDINGS.name }) { Text("All ${recs.size} recordings ›") } }
        }

        item {
            val used = FileStore.addedBytes()
            PlainText(
                "Files stay on this device, in Kite's own storage. Nothing is uploaded. " +
                    (if (used > 0) "Your files use ${FileLibrary.sizeText(used)}. " else "") +
                    "Delete all data or uninstalling removes them.",
                muted = true,
            )
        }
    }

    if (askWhat) {
        WhatDialog(onDismiss = { askWhat = false }) { c ->
            target = c.slug
            askWhat = false
            askSource = true
        }
    }
    if (askSource) {
        val cat = target?.let { FileCategory.ofSlug(it) }
        SourceDialog(
            category = cat,
            onDismiss = { askSource = false },
            onGallery = {
                askSource = false
                gallery.launchSafely(context, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo), "choosing photos")
            },
            onFiles = {
                askSource = false
                picker.launchSafely(context, arrayOf("application/pdf", "image/*", "video/*", "text/plain"), "choosing files")
            },
            onCamera = {
                askSource = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
                else cameraPerm.launch(Manifest.permission.CAMERA)
            },
            hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY),
        )
    }
    menuFor?.let { e ->
        FileActions(
            e,
            onDismiss = { menuFor = null },
            onOpen = { menuFor = null; openOrView(context, e) { viewing = it } },
            onShare = { menuFor = null; share(context, e) },
            onReality = {
                menuFor = null
                RealityState.open(android.net.Uri.fromFile(FileStore.file(context, e)), e.name)
                onReality()
            },
            onRename = { menuFor = null; renaming = e },
            onMove = { menuFor = null; moving = e },
            onDelete = { menuFor = null; deleting = e },
        )
    }
    renaming?.let { e ->
        var name by remember(e.id) { mutableStateOf(e.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { scope.launch { FileStore.rename(context, e, name) }; renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    moving?.let { e ->
        WhatDialog(title = "Move to", current = e.category, onDismiss = { moving = null }) { c ->
            scope.launch { FileStore.move(context, e, c) }
            message = "Moved to ${c.label}."
            moving = null
        }
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this file?") },
            text = { Text("${e.name} is removed from this device. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { scope.launch { FileStore.delete(context, e) }; message = "Deleted."; deleting = null }) {
                    Text("Delete", color = DashColors.bad)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    viewing?.let { e ->
        if (e.kind == FileKind.VIDEO) {
            VideoViewer(
                e, FileStore.file(context, e),
                onClose = { viewing = null },
                onShare = { share(context, e) },
                onOtherApp = { openElsewhere(context, e) },
                onReality = if (FileLibrary.canReplay(e)) {
                    {
                        viewing = null
                        RealityState.open(Uri.fromFile(FileStore.file(context, e)), e.name)
                        onReality()
                    }
                } else null,
                onDelete = { viewing = null; deleting = e },
            )
        } else {
            ImageViewer(e, onClose = { viewing = null }, onShare = { share(context, e) })
        }
    }
}

private const val MAX_PICK = 20
private const val PREVIEW = 5

private fun paperKind(c: FileCategory): PaperKind? = when (c) {
    FileCategory.RC -> PaperKind.RC
    FileCategory.LICENCE -> PaperKind.LICENCE
    FileCategory.INSURANCE -> PaperKind.INSURANCE
    FileCategory.PUC -> PaperKind.PUC
    FileCategory.FASTAG -> PaperKind.FASTAG
    FileCategory.SERVICE -> PaperKind.SERVICE
    else -> null
}

private val DUE = DateTimeFormatter.ofPattern("d MMM yyyy")

/** "Renew by 12 Mar 2027" in the colour of how soon, from the dates on the Papers page. */
@Composable
private fun DueLine(kind: PaperKind) {
    val date = PapersStore.dates[kind] ?: return
    val u = CarPapers.urgency(date, LocalDate.now())
    val days = CarPapers.daysLeft(date, LocalDate.now())
    val text = if (days < 0) "Expired on ${date.format(DUE)}" else "Due ${date.format(DUE)}"
    Text(text, fontSize = 14.sp, color = urgencyColor(u), modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
}

private fun categoryIcon(c: FileCategory): ImageVector = when (c) {
    FileCategory.RC, FileCategory.FASTAG -> KiteIcons.Car
    FileCategory.LICENCE -> KiteIcons.Doc
    FileCategory.INSURANCE, FileCategory.PUC, FileCategory.SERVICE, FileCategory.OTHER -> KiteIcons.Doc
    FileCategory.HEALTH -> KiteIcons.Doc
    FileCategory.RECORDING -> KiteIcons.Movie
    FileCategory.FOOTAGE -> KiteIcons.ThreeSixty
}

@Composable
private fun PaperTile(c: FileCategory, count: Int, modifier: Modifier, onClick: () -> Unit) {
    val pal = LocalPalette.current
    Card(
        colors = CardDefaults.cardColors(containerColor = pal.card.c()),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.focusRing(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp)) {
            Box(
                Modifier.size(40.dp).background(pal.accent.c().copy(alpha = 0.15f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(categoryIcon(c), contentDescription = null, tint = pal.accent.c(), modifier = Modifier.size(22.dp)) }
            Text(c.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
            Text(
                if (count == 0) "Tap to add" else "$count file${if (count == 1) "" else "s"}",
                fontSize = 13.sp,
                color = if (count == 0) pal.accent.c() else pal.muted.c(),
            )
            val kind = paperKind(c)
            val date = kind?.let { PapersStore.dates[it] }
            if (date != null) {
                val u = CarPapers.urgency(date, LocalDate.now())
                Text(
                    if (CarPapers.daysLeft(date, LocalDate.now()) < 0) "Expired" else "Due ${date.format(DUE)}",
                    fontSize = 12.sp,
                    color = urgencyColor(u),
                    maxLines = 1,
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.fileRows(
    list: List<FileEntry>,
    empty: String,
    onOpen: (FileEntry) -> Unit,
    onMenu: (FileEntry) -> Unit,
) {
    if (list.isEmpty()) {
        item { PlainText(empty, muted = true) }
        return
    }
    items(list.size, key = { list[it].id }) { i ->
        FileRow(list[i], onOpen, onMenu)
        if (i < list.size - 1) HorizontalDivider()
    }
}

@Composable
private fun FileRow(e: FileEntry, onOpen: (FileEntry) -> Unit, onMenu: (FileEntry) -> Unit) {
    val pal = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().focusRing().clickable { onOpen(e) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileThumb(e, 56)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.name, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(FileLibrary.subtitle(e), fontSize = 13.sp, color = pal.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { onMenu(e) }) { Icon(KiteIcons.MoreVert, contentDescription = "More for ${e.name}") }
    }
}

@Composable
private fun FileThumb(e: FileEntry, sizeDp: Int) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val bmp by produceState<Bitmap?>(Thumbs.cached(e, px), e.id, e.bytes) { if (value == null) value = Thumbs.load(context, e, px) }
    Box(
        Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)).background(pal.accent.c().copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) {
            Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (e.kind == FileKind.VIDEO) {
                Box(Modifier.size(24.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    Icon(KiteIcons.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            val icon = when (e.kind) {
                FileKind.PDF -> KiteIcons.Pdf
                FileKind.IMAGE -> KiteIcons.Image
                FileKind.VIDEO -> KiteIcons.Movie
                else -> KiteIcons.Doc
            }
            Icon(icon, contentDescription = null, tint = pal.accent.c(), modifier = Modifier.size(26.dp))
        }
    }
}

/** The Reality view entry: compact, the button under its own text so the text keeps the width. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RealityCard(onPick: () -> Unit) {
    val pal = LocalPalette.current
    Card(
        colors = CardDefaults.cardColors(containerColor = pal.card.c(), contentColor = pal.text.c()),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, pal.accent.c().copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(44.dp).background(pal.accent.c().copy(alpha = 0.15f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(KiteIcons.ThreeSixty, contentDescription = null, tint = pal.accent.c(), modifier = Modifier.size(26.dp)) }
            Column(Modifier.weight(1f)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                    Text("Reality view", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "In development", fontSize = 11.sp, color = DashColors.warn,
                        modifier = Modifier.padding(top = 2.dp)
                            .border(1.dp, DashColors.warn, RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 1.dp),
                    )
                }
                Text(
                    "Turn a 360° car video into a 3D view. Kite reads the car's movement from the picture alone.",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = pal.muted.c(),
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
                Button(onClick = onPick) { Text("Choose video") }
            }
        }
    }
}

/** Step 1 of Add: what is it? Papers first, then the other shelves. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhatDialog(title: String = "What are you adding?", current: FileCategory? = null, onDismiss: () -> Unit, onPick: (FileCategory) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                FileGroup.entries.forEach { g ->
                    Text(g.title, fontSize = 13.sp, color = LocalPalette.current.muted.c(), modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FileCategory.of(g).forEach { c ->
                            FilterChip(selected = c == current, onClick = { onPick(c) }, label = { Text(c.label) })
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Step 2 of Add: from where? */
@Composable
private fun SourceDialog(
    category: FileCategory?,
    onDismiss: () -> Unit,
    onGallery: () -> Unit,
    onFiles: () -> Unit,
    onCamera: () -> Unit,
    hasCamera: Boolean,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (category != null) "Add to ${category.label}" else "Add a file") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SourceRow(KiteIcons.Image, "Photo or video", "From your gallery. Kite sees only what you pick.", onGallery)
                SourceRow(KiteIcons.Pdf, "PDF or other file", "From Files, Downloads or Drive.", onFiles)
                if (hasCamera) SourceRow(KiteIcons.Camera, "Take a photo", "Of the paper itself. Kite asks for the camera once.", onCamera)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SourceRow(icon: ImageVector, title: String, note: String, onClick: () -> Unit) {
    val pal = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).focusRing().clickable(onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = pal.accent.c(), modifier = Modifier.size(28.dp))
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(note, fontSize = 13.sp, color = pal.muted.c())
        }
    }
}

@Composable
private fun FileActions(
    e: FileEntry,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onReality: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text(FileLibrary.subtitle(e), fontSize = 13.sp, color = LocalPalette.current.muted.c(), modifier = Modifier.padding(bottom = 8.dp))
                ActionRow("Open", onOpen)
                ActionRow("Share", onShare)
                if (FileLibrary.canReplay(e)) ActionRow("Open in reality view", onReality)
                if (!e.found) {
                    ActionRow("Rename", onRename)
                    ActionRow("Move to another shelf", onMove)
                }
                ActionRow("Delete", onDelete, color = DashColors.bad)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ActionRow(text: String, onClick: () -> Unit, color: Color = Color.Unspecified) {
    Text(
        text,
        fontSize = 16.sp,
        color = color,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).focusRing().clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 6.dp),
    )
}

/** A photo full screen, inside Kite. */
@Composable
private fun ImageViewer(e: FileEntry, onClose: () -> Unit, onShare: () -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val px = with(LocalDensity.current) { minOf(maxWidth, maxHeight).roundToPx() }
            val bmp by produceState<Bitmap?>(null, e.id) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Thumbs.image(FileStore.file(context, e), px) }.getOrNull() }
            }
            bmp?.let { Image(it.asImageBitmap(), contentDescription = e.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onShare) { Text("Share") }
                Button(onClick = onClose) { Text("Close") }
            }
            Text(e.name, color = Color.White, fontSize = 14.sp, modifier = Modifier.align(Alignment.BottomStart).padding(16.dp))
        }
    }
}

/** Photos and videos open inside Kite; PDFs and the rest in the device's viewer. */
private fun openOrView(context: android.content.Context, e: FileEntry, view: (FileEntry) -> Unit) {
    if (e.kind == FileKind.IMAGE || e.kind == FileKind.VIDEO) { view(e); return }
    openElsewhere(context, e)
}

private fun openElsewhere(context: android.content.Context, e: FileEntry) {
    val uri = FileStore.uriOf(context, FileStore.file(context, e))
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, FileStore.mimeOf(e))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    safeStart(context, intent, "opening ${e.kind.label.lowercase()} files")
}

private fun share(context: android.content.Context, e: FileEntry) {
    val uri = FileStore.uriOf(context, FileStore.file(context, e))
    val send = Intent(Intent.ACTION_SEND)
        .setType(FileStore.mimeOf(e).replace("video/*", "video/mp4"))
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, e.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (safeShare(context, send, "Share ${e.name}")) AppLog.i("files", "Shared a ${e.kind.name}")
}
