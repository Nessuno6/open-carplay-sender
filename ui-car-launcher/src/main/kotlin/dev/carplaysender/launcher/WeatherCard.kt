package dev.carplaysender.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.carplaysender.dashboard.style.Style
import kotlin.random.Random

/** One UI's weather, like Samsung's own: the greeting over a calm picture of the sky, and a large thin temperature. */
@Composable
internal fun WeatherCard(weather: Weather, greeting: String, line: String, modifier: Modifier) {
    if (Style.expressive) return ExpressiveWeatherCard(weather, greeting, line, modifier)
    Box(modifier.clip(CarDimens.Panel)) {
        SkyPicture(weather, Modifier.fillMaxSize())
        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(greeting, style = Style.type.toolbarTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(line, style = Style.type.body, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
                Text(weather.temperature(usesFahrenheit()), style = Style.type.toolbarTitle.copy(fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Light), color = Color.White, maxLines = 1)
                Text(weather.sky.label, style = Style.type.body, color = Color.White, maxLines = 1)
            }
        }
    }
}

/** Stands still: everything that moves is encoded and sent to the car. Dark enough for white text in every weather. */
@Composable
private fun SkyPicture(weather: Weather, modifier: Modifier) = Canvas(modifier) {
    val (top, bottom) = colors(weather)
    drawRect(Brush.verticalGradient(listOf(top, bottom)))
    // The greeting stays readable on any of them.
    drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .28f), Color.Black.copy(alpha = .06f), Color.Black.copy(alpha = .2f))))
    val sky = weather.sky
    val open = sky == Sky.CLEAR || sky == Sky.PARTLY
    if (!weather.day && open) stars()
    if (open) if (weather.day) sun() else moon(bottom)
    when (sky) {
        Sky.CLEAR -> Unit
        Sky.PARTLY -> cloud(.72f, .78f, .5f, .34f)
        Sky.FOG -> for (i in 0..3) band(.28f + .2f * i)
        else -> {
            cloud(.3f, .12f, .62f, .2f)
            cloud(.58f, .2f, .8f, .26f)
            cloud(.92f, .1f, .7f, .2f)
        }
    }
    when (sky) {
        Sky.RAIN -> rain(46)
        Sky.STORM -> { rain(34); lightning() }
        Sky.SNOW -> snow()
        else -> Unit
    }
}

private fun colors(weather: Weather): Pair<Color, Color> = when (weather.sky) {
    Sky.CLEAR, Sky.PARTLY -> if (weather.day) Color(0xFF1B62BD) to Color(0xFF4C93D9) else Color(0xFF0B1433) to Color(0xFF2A3B73)
    Sky.CLOUDY, Sky.FOG -> if (weather.day) Color(0xFF5A6B7E) to Color(0xFF7D8D9E) else Color(0xFF1C232E) to Color(0xFF39434F)
    Sky.RAIN -> if (weather.day) Color(0xFF3B5068) to Color(0xFF5E7891) else Color(0xFF111A26) to Color(0xFF2B3B4D)
    Sky.SNOW -> if (weather.day) Color(0xFF6480A0) to Color(0xFF8DA5BF) else Color(0xFF1E2A40) to Color(0xFF455673)
    Sky.STORM -> if (weather.day) Color(0xFF2E3350) to Color(0xFF545A7C) else Color(0xFF10111F) to Color(0xFF2F3150)
}

/** Between the greeting and the temperature. */
private val DrawScope.light get() = Offset(size.width * .64f, size.height * .36f)

private fun DrawScope.sun() {
    val r = size.height * .16f
    for ((part, alpha) in listOf(3.1f to .07f, 2.3f to .1f, 1.6f to .16f)) drawCircle(Color.White.copy(alpha = alpha), r * part, light)
    drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFE69A), Color(0xFFFFC53D)), light.y - r, light.y + r), r, light)
}

private fun DrawScope.moon(behind: Color) {
    val r = size.height * .15f
    for ((part, alpha) in listOf(2.4f to .05f, 1.6f to .08f)) drawCircle(Color.White.copy(alpha = alpha), r * part, light)
    drawCircle(Color(0xFFF1F3FA), r, light)
    for ((x, y, part) in listOf(Triple(-.3f, -.2f, .24f), Triple(.3f, .25f, .18f), Triple(.2f, -.4f, .12f))) {
        drawCircle(behind.copy(alpha = .22f), r * part, light + Offset(r * x, r * y))
    }
}

private fun DrawScope.stars() {
    val random = Random(7)
    repeat(42) {
        drawCircle(Color.White.copy(alpha = .3f + random.nextFloat() * .6f), (.5f + random.nextFloat()).dp.toPx(), Offset(random.nextFloat() * size.width, random.nextFloat() * size.height))
    }
}

/** @param x and [y] the middle, as parts of the card; [width] as a part of its height doubled */
private fun DrawScope.cloud(x: Float, y: Float, width: Float, alpha: Float) {
    val w = size.height * 2 * width
    val middle = Offset(size.width * x, size.height * y)
    val puffs = Path().apply {
        for ((dx, dy, r) in listOf(Triple(-.34f, .05f, .16f), Triple(-.12f, -.08f, .22f), Triple(.14f, -.04f, .2f), Triple(.34f, .06f, .15f), Triple(0f, .1f, .2f))) {
            val one = Path().apply { addOval(Rect(middle + Offset(w * dx, w * dy), w * r)) }
            op(this, one, PathOperation.Union)
        }
    }
    // Lit from above, and fading below like real ones.
    drawPath(puffs, Brush.verticalGradient(listOf(Color.White.copy(alpha = alpha * 1.5f), Color.White.copy(alpha = alpha * .35f)), middle.y - w * .3f, middle.y + w * .28f))
}

private fun DrawScope.band(y: Float) =
    drawLine(Color.White.copy(alpha = .16f), Offset(size.width * .05f, size.height * y), Offset(size.width * .95f, size.height * y), size.height * .1f, StrokeCap.Round)

private fun DrawScope.rain(drops: Int) {
    val random = Random(3)
    val length = size.height * .13f
    repeat(drops) {
        val from = Offset(random.nextFloat() * size.width, size.height * (.3f + random.nextFloat() * .65f))
        drawLine(Color(0xFFCFE6FF).copy(alpha = .25f + random.nextFloat() * .3f), from, from + Offset(-length * .28f, length), 1.3.dp.toPx(), StrokeCap.Round)
    }
}

private fun DrawScope.snow() {
    val random = Random(5)
    repeat(48) {
        drawCircle(Color.White.copy(alpha = .45f + random.nextFloat() * .45f), (1f + random.nextFloat() * 1.6f).dp.toPx(), Offset(random.nextFloat() * size.width, size.height * (.2f + random.nextFloat() * .8f)))
    }
}

private fun DrawScope.lightning() {
    val u = size.height * .085f
    val start = Offset(size.width * .67f, size.height * .3f)
    drawPath(Path().apply {
        moveTo(start.x, start.y)
        for ((x, y) in listOf(-1.4f to 3f, -.2f to 3f, -1.2f to 6f, 1.6f to 2.2f, .3f to 2.2f, 1.2f to 0f)) lineTo(start.x + x * u, start.y + y * u)
        close()
    }, Color(0xFFFFE57F))
}
