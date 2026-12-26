package app.kite.probe.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.CatalogueCar
import app.kite.probe.domain.usecase.CarColours
import app.kite.probe.domain.usecase.PlateCheck
import app.kite.probe.domain.usecase.Plates
import app.kite.probe.domain.usecase.RtoList
import app.kite.probe.trip.CarProfile
import app.kite.probe.trip.ServiceState

/*
 * View cards for My profile and Car settings (owner, 18 Dec 2026): the page opens on a centred
 * card with the saved details and an Edit button. With nothing saved yet it offers to create one.
 */

/** The frame of a view card: centred, at most 560 dp wide. */
@Composable
internal fun HeroCard(content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Card(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(vertical = 8.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
            border = p.border?.let { BorderStroke(1.dp, it.c()) },
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) { content() }
        }
    }
}

/** Nothing saved yet: an icon, a line of text and one button. */
@Composable
internal fun EmptyHero(icon: ImageVector, title: String, text: String, button: String, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    HeroCard {
        Box(Modifier.size(96.dp).background(p.background.c(), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = p.muted.c(), modifier = Modifier.size(56.dp))
        }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Text(text, fontSize = 15.sp, color = p.muted.c(), textAlign = TextAlign.Center)
        Button(onClick = onClick, enabled = enabled, modifier = Modifier.padding(top = 10.dp)) { Text(button, fontSize = 16.sp) }
    }
}

@Composable
private fun EditButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.padding(top = 12.dp)) {
        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(if (enabled) label else "$label (park first)", fontSize = 16.sp, modifier = Modifier.padding(start = 8.dp))
    }
}

/** An icon and a line of text, centred. */
@Composable
private fun IconLine(icon: ImageVector, text: String) {
    val p = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = p.accent.c(), modifier = Modifier.size(18.dp))
        Text(text, fontSize = 16.sp, modifier = Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- My profile

/** The owner's saved profile as a card. [place]: "Town, District, State, Country", already worded. */
@Composable
internal fun PersonCard(
    name: String,
    photo: Bitmap?,
    place: String,
    phone: String,
    email: String,
    pin: String,
    editable: Boolean,
    onEdit: () -> Unit,
) {
    val p = LocalPalette.current
    HeroCard {
        Box(
            Modifier.size(128.dp).clip(CircleShape).background(p.background.c()).border(3.dp, p.accent.c(), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (photo != null) {
                Image(photo.asImageBitmap(), contentDescription = "Your photo", contentScale = ContentScale.Crop, modifier = Modifier.size(128.dp))
            } else {
                Text(name.trim().take(1).uppercase().ifEmpty { "?" }, fontSize = 48.sp, fontWeight = FontWeight.Bold, color = p.accent.c())
            }
        }
        Text(name.ifBlank { "No name yet" }, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
        if (place.isNotBlank()) Text(place, fontSize = 15.sp, color = p.muted.c(), textAlign = TextAlign.Center)
        HorizontalDivider(Modifier.padding(vertical = 10.dp).widthIn(max = 320.dp))
        if (phone.isNotBlank()) IconLine(Icons.Filled.Phone, phone)
        if (email.isNotBlank()) IconLine(Icons.Filled.Email, email)
        if (pin.isNotBlank()) IconLine(Icons.Filled.Place, "PIN $pin")
        if (phone.isBlank() && email.isBlank() && pin.isBlank()) Text("No phone, email or PIN saved.", fontSize = 14.sp, color = p.muted.c())
        EditButton("Edit profile", editable, onEdit)
    }
}

internal fun emptyProfileIcon(): ImageVector = Icons.Filled.Person

// ---------------------------------------------------------------- Car settings

/** True when the owner has not described the car yet. */
internal fun carIsEmpty(c: CarProfile): Boolean =
    c.make.isNullOrBlank() && c.model.isNullOrBlank() && c.plate.isNullOrBlank() && (c.name.isBlank() || c.name == "My car")

/** The saved car as a card: colour, names, number plate, key figures, odometer and oil. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CarCard(car: CarProfile, listed: CatalogueCar?, rto: RtoList, odometerKm: Double?, editable: Boolean, onEdit: () -> Unit) {
    val p = LocalPalette.current
    val hex = car.colourHex
    HeroCard {
        val paint = hex?.let { Color(CarColours.argb(it)) } ?: p.background.c()
        Box(
            Modifier.size(112.dp).background(paint, CircleShape).border(3.dp, p.accent.c(), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(KiteIcons.Car, contentDescription = null, tint = if (hex != null && !CarColours.isDark(hex)) Color.Black else Color.White, modifier = Modifier.size(60.dp))
        }
        Text(car.name.ifBlank { "My car" }, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
        val makeModel = listOfNotNull(car.make, car.model).joinToString(" ")
        if (makeModel.isNotBlank()) Text(makeModel, fontSize = 18.sp, textAlign = TextAlign.Center)
        val variantYear = listOfNotNull(car.variant, car.year?.toString()).joinToString(" · ")
        if (variantYear.isNotBlank()) Text(variantYear, fontSize = 15.sp, color = p.muted.c(), textAlign = TextAlign.Center)
        car.plate?.takeIf { it.isNotBlank() }?.let { plate ->
            NumberPlate(plate, Modifier.padding(top = 10.dp))
            val office = (Plates.check(plate) as? PlateCheck.State)?.let { rto.forPlate(it) }
            office?.let { Text("${it.code}: ${it.office} RTO", fontSize = 13.sp, color = p.muted.c()) }
        }
        val facts = listOfNotNull(
            car.colourName,
            car.fuelType.replaceFirstChar { it.uppercase() },
            listed?.gearbox?.takeIf { it.isNotBlank() },
            "${f1(car.displacementLitres)} L engine",
            "${f0(car.tankLitres)} L tank",
            "about ${f1(car.typicalKmPerLitre)} km/L",
            "red line ${car.redlineRpm} rpm",
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        ) { facts.forEach { FactChip(it) } }
        HorizontalDivider(Modifier.padding(vertical = 10.dp).widthIn(max = 320.dp))
        val oil = app.kite.probe.trip.Drive.dash?.oil
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            CardStat("Odometer", odometerKm?.let { "${f0(it)} km" } ?: "not set")
            CardStat(
                "Oil change",
                when (oil?.state) {
                    null, ServiceState.UNKNOWN -> "not set"
                    ServiceState.OVERDUE -> "overdue"
                    else -> oil.dueInKm?.let { "in ${f0(it)} km" } ?: oil.dueInDays?.let { "in $it days" } ?: "set"
                },
                if (oil?.state == ServiceState.OVERDUE) DashColors.bad else if (oil?.state == ServiceState.SOON) DashColors.warn else null,
            )
        }
        EditButton("Edit car", editable, onEdit)
    }
}

/** An Indian number plate: black letters on white, the IND strip on the left. */
@Composable
internal fun NumberPlate(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.background(Color.White, RoundedCornerShape(6.dp)).border(2.dp, Color.Black, RoundedCornerShape(6.dp)).height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(22.dp).height(44.dp).background(Color(0xFF1A3D9C), RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("IND", fontSize = 7.sp, color = Color.White, fontWeight = FontWeight.Bold) }
        Text(
            text.uppercase(), fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = Color.Black,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }
}

@Composable
private fun FactChip(text: String) {
    val p = LocalPalette.current
    Text(
        text, fontSize = 13.sp,
        modifier = Modifier.background(p.background.c(), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun CardStat(label: String, value: String, tone: Color? = null) {
    val p = LocalPalette.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 13.sp, color = p.muted.c())
        Text(value, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = tone ?: p.text.c())
    }
}
