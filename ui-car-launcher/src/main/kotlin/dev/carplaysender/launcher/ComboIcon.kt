package dev.carplaysender.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The apps of a combination the way they will be on screen: a large one and smaller ones beside it. */
@Composable
internal fun ComboIcon(apps: List<CarApp>, height: Dp, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Image(apps.first().icon, null, Modifier.size(height))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val small = if (apps.size > 2) (height - 2.dp) / 2 else height * .6f
            for (app in apps.drop(1)) Image(app.icon, null, Modifier.size(small))
        }
    }
}
