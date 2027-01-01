package dev.carplaysender.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/**
 * Material 3 Expressive's weather: no picture of a sky, but big shapes in the colours of the wallpaper. Days are
 * primary and nights tertiary. The temperature lies on the shape of the weather.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpressiveWeatherCard(weather: Weather, greeting: String, line: String, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val container = if (weather.day) scheme.primaryContainer else scheme.tertiaryContainer
    val onContainer = if (weather.day) scheme.onPrimaryContainer else scheme.onTertiaryContainer
    val strong = if (weather.day) scheme.primary else scheme.tertiary
    val onStrong = if (weather.day) scheme.onPrimary else scheme.onTertiary
    BoxWithConstraints(modifier.clip(CarDimens.ExpressivePanel).background(container)) {
        val badge = minOf(maxHeight * .78f, maxWidth * .32f, 132.dp)
        Decoration(weather, strong.copy(alpha = .16f))
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(badge).background(strong, badgeShape(weather)), contentAlignment = Alignment.Center) {
                Text(weather.temperature(usesFahrenheit()), style = MaterialTheme.typography.headlineMediumEmphasized, color = onStrong, maxLines = 1)
            }
            Column(Modifier.weight(1f)) {
                Text(greeting, style = MaterialTheme.typography.titleLargeEmphasized, color = onContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(weather.sky.label, style = MaterialTheme.typography.titleMediumEmphasized, color = onContainer, maxLines = 1)
                Text(line, style = MaterialTheme.typography.bodyMedium, color = onContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun badgeShape(weather: Weather): Shape = when (weather.sky) {
    Sky.CLEAR -> if (weather.day) MaterialShapes.VerySunny.toShape() else CircleShape
    Sky.PARTLY -> MaterialShapes.Cookie9Sided.toShape()
    Sky.CLOUDY -> MaterialShapes.Puffy.toShape()
    Sky.FOG -> MaterialShapes.Bun.toShape()
    Sky.RAIN -> MaterialShapes.Cookie4Sided.toShape()
    Sky.SNOW -> MaterialShapes.Flower.toShape()
    Sky.STORM -> MaterialShapes.SoftBurst.toShape()
}

/** The same weather once more, large and faint behind the text, and cut off by the card. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Decoration(weather: Weather, color: Color) {
    val sun = MaterialShapes.VerySunny.toShape()
    val cloud = MaterialShapes.Puffy.toShape()
    val flower = MaterialShapes.Flower.toShape()
    val star = MaterialShapes.Cookie4Sided.toShape()
    val burst = MaterialShapes.Burst.toShape()
    Canvas(Modifier.fillMaxSize()) {
        when (weather.sky) {
            Sky.CLEAR -> if (weather.day) at(.9f, .12f, 1.5f, color, sun) else {
                at(.9f, .42f, 1f, color, Crescent)
                for ((x, y, size) in listOf(Triple(.7f, .18f, .14f), Triple(.76f, .8f, .1f), Triple(.62f, .6f, .08f))) at(x, y, size, color, star)
            }
            Sky.PARTLY -> {
                if (weather.day) at(.92f, .12f, 1.05f, color, sun) else at(.93f, .3f, .7f, color, Crescent)
                at(.76f, .98f, 1f, color, cloud)
            }
            Sky.CLOUDY -> {
                at(.94f, .2f, 1.25f, color, cloud)
                at(.7f, 1f, .9f, color, cloud)
            }
            Sky.FOG -> for ((x, y, width) in listOf(Triple(.86f, .2f, .5f), Triple(.72f, .5f, .62f), Triple(.9f, .8f, .44f))) {
                val thick = size.height * .16f
                drawLine(color, Offset(size.width * (x - width / 2), size.height * y), Offset(size.width * (x + width / 2), size.height * y), thick, StrokeCap.Round)
            }
            Sky.RAIN -> drops(color, 9)
            Sky.SNOW -> {
                val random = Random(4)
                repeat(8) { i -> at(.5f + .5f * i / 8 + random.nextFloat() * .05f, .12f + random.nextFloat() * .76f, .16f + random.nextFloat() * .2f, color, flower, random.nextFloat() * 60) }
            }
            Sky.STORM -> {
                at(.92f, .3f, 1.5f, color, burst)
                drops(color, 4)
            }
        }
    }
}

private fun DrawScope.drops(color: Color, count: Int) {
    val random = Random(8)
    val length = size.height * .26f
    repeat(count) { i ->
        val from = Offset(size.width * (.5f + .5f * i / count), size.height * (.1f + random.nextFloat() * .55f))
        drawLine(color, from, from + Offset(-length * .33f, length), size.height * .085f, StrokeCap.Round)
    }
}

/** @param x and [y] the middle, as parts of the card; [part] is the size, as a part of its height */
private fun DrawScope.at(x: Float, y: Float, part: Float, color: Color, shape: Shape, turned: Float = 0f) {
    val side = size.height * part
    val outline = shape.createOutline(Size(side, side), layoutDirection, this)
    translate(size.width * x - side / 2, size.height * y - side / 2) { rotate(turned, Offset(side / 2, side / 2)) { drawOutline(outline, color) } }
}

private val Crescent = GenericShape { size, _ ->
    val full = Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) }
    val shadow = Path().apply { addOval(Rect(size.width * .3f, -size.height * .12f, size.width * 1.2f, size.height * .78f)) }
    op(full, shadow, PathOperation.Difference)
}
