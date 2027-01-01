package dev.carplaysender.launcher

import dev.carplaysender.dashboard.style.AppIcon
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

/** Stands for our own favourites window wherever an app's package is expected. */
const val FAVOURITES_APP = "dev.carplaysender.car.favourites"

/** The phone's favourite contacts, to call them. Behaves like an app: it can be half of a split screen, and Back closes it. */
class FavouritesActivity : CarActivity() {
    override fun onBack() = finishAndRemoveTask()

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) = Favourites()
}

internal data class Favourite(val id: Long, val name: String, val number: String, val photo: ImageBitmap?)

@Composable
private fun Favourites() {
    val context = LocalContext.current
    val allowed by produceState(mayCall(context)) {
        while (!value) { // the user may be allowing it on the phone right now
            delay(2_000)
            value = mayCall(context)
        }
    }
    val people by produceState<List<Favourite>?>(null, allowed) {
        while (allowed) {
            value = favourites(context)
            delay(60_000)
        }
    }
    // Calling takes two taps, because a bump in the road must not call anyone.
    var asked by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(asked) {
        if (asked != null) {
            delay(ASK_MS)
            asked = null
        }
    }
    Box(Modifier.fillMaxSize().background(CarColors.Page).padding(6.dp).clip(CarDimens.Panel).background(CarColors.Card), contentAlignment = Alignment.Center) {
        when {
            !allowed -> Hint("Favourite contacts", "Allow contacts and calls in the phone app's settings")
            people?.isEmpty() == true -> Hint("No favourites yet", "Mark contacts as favourites on your phone")
            else -> LazyVerticalGrid(
                GridCells.Adaptive(92.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(people.orEmpty(), key = { it.id }) { person ->
                    Person(person, asked == person.id) {
                        if (asked == person.id) {
                            asked = null
                            call(context, person)
                        } else asked = person.id
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(title: String, text: String) {
    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = Style.type.listPrimary, color = Style.colors.onSurface, textAlign = TextAlign.Center)
        Text(text, style = Style.type.listSecondary, color = Style.colors.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Person(person: Favourite, asking: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.pressable(RecoilKind.Button, Style.shapes.tile, onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(if (Style.expressive) 64.dp else 56.dp).clip(if (Style.expressive) avatarShape(person.id) else CircleShape).background(if (asking) CarColors.Charging else CarColors.Shortcuts), contentAlignment = Alignment.Center) {
            when {
                asking -> Icon(AppIcon.CALL.painter(), null, tint = if (Style.expressive && !Style.colors.isDark) Color.White else Color.Black, modifier = Modifier.size(30.dp))
                person.photo != null -> Image(person.photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else -> Text(initials(person.name), style = Style.type.toolbarTitle, color = Style.colors.onSurface)
            }
        }
        Text(
            if (asking) "Tap to call" else person.name, style = Style.type.listSecondary, color = Style.colors.onSurface,
            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth()
        )
    }
}

internal fun initials(name: String): String =
    name.split(' ').filter { it.firstOrNull()?.isLetterOrDigit() == true }.let { listOfNotNull(it.firstOrNull(), it.drop(1).lastOrNull()) }
        .joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

/** What the favourites window needs; asked for in the phone app. */
val FAVOURITES_PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)

/**
 * Invented people instead of the user's, for pictures anyone may see. Turned on from a computer with
 * `adb shell settings put global carplaysender_demo_contacts 1`, and off with `0`.
 */
private fun isDemo(context: Context) = Settings.Global.getInt(context.contentResolver, "carplaysender_demo_contacts", 0) == 1

private val DEMO_PEOPLE = listOf("Alex", "Sam Rivera", "Mia", "Noah Kim", "Emma", "Leo Novak")
    .mapIndexed { i, name -> Favourite(i.toLong(), name, number = "", photo = null) }

fun mayCall(context: Context): Boolean = isDemo(context) || FAVOURITES_PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

private fun call(context: Context, person: Favourite) {
    if (person.number.isEmpty()) return // nobody real
    try {
        context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", person.number, null), null)
    } catch (e: SecurityException) { // taken away meanwhile
        Log.w("Favourites", "Not allowed to call")
    }
}

/** Favourites with a phone number, by name. Of several numbers the default one, else a mobile one, else the first. */
private suspend fun favourites(context: Context): List<Favourite> = withContext(Dispatchers.IO) {
    if (isDemo(context)) return@withContext DEMO_PEOPLE
    class Row(val id: Long, val name: String, val number: String, val photo: String?, val rank: Int)
    val rows = mutableListOf<Row>()
    try {
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.PHOTO_THUMBNAIL_URI, Phone.IS_SUPER_PRIMARY, Phone.TYPE),
            "${Phone.STARRED} = 1", null, "${Phone.SORT_KEY_PRIMARY} ASC"
        )?.use {
            while (it.moveToNext()) {
                val number = it.getString(2) ?: continue
                val rank = if (it.getInt(4) != 0) 0 else if (it.getInt(5) == Phone.TYPE_MOBILE) 1 else 2
                rows += Row(it.getLong(0), it.getString(1) ?: number, number, it.getString(3), rank)
            }
        }
    } catch (e: SecurityException) { // taken away meanwhile
        Log.w("Favourites", "Not allowed to read contacts")
    }
    rows.groupBy { it.id }.values.map { numbers ->
        val best = numbers.minBy { it.rank }
        val photo = best.photo?.let { uri ->
            runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))).asImageBitmap() }.getOrNull()
        }
        Favourite(best.id, best.name, best.number, photo)
    }
}

/** A star, like the favourites of Samsung's phone app. */
internal fun favouritesIcon(size: Int): ImageBitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF9F0A.toInt() }
    val radius = size * .28f
    canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, paint)
    val star = AndroidPath()
    for (i in 0 until 10) {
        val length = size * if (i % 2 == 0) .31f else .145f
        val angle = PI * i / 5 - PI / 2
        val x = size * .5f + length * cos(angle).toFloat()
        val y = size * .52f + length * sin(angle).toFloat()
        if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
    }
    star.close()
    paint.color = android.graphics.Color.WHITE
    paint.style = AndroidPaint.Style.FILL_AND_STROKE
    paint.strokeJoin = AndroidPaint.Join.ROUND
    paint.strokeWidth = size * .05f
    canvas.drawPath(star, paint)
    return bitmap.asImageBitmap()
}

private const val ASK_MS = 4_000L
