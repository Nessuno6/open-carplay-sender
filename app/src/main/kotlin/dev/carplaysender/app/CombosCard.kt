package dev.carplaysender.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiCardGroup
import dev.carplaysender.dashboard.oneui.OneUiListRow
import dev.carplaysender.dashboard.oneui.OneUiTextButton
import dev.carplaysender.dashboard.oneui.OneUiTickOption
import dev.carplaysender.dashboard.oneui.OneUiTickRow
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.launcher.Combo
import dev.carplaysender.launcher.FAVOURITES_APP
import dev.carplaysender.launcher.FAVOURITES_PERMISSIONS
import dev.carplaysender.launcher.mayCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Sets up which apps open together from the bar at the bottom of the car screen. */
@Composable
internal fun CombosCard() {
    val context = LocalContext.current
    val preferences = CarPreferences.get(context)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    val combos = settings.combos
    val names by produceState(SPECIAL_SLOTS) { value = SPECIAL_SLOTS + installedApps(context) }
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    var allowed by remember { mutableStateOf(mayCall(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = mayCall(context) } // may come back from Android's settings
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        allowed = mayCall(context)
        // After two refusals Android does not ask any more.
        val final = answers.any { (permission, granted) -> !granted && (context as? Activity)?.shouldShowRequestPermissionRationale(permission) == false }
        if (!allowed && final) context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        )
    }
    fun change(edit: MutableList<Combo>.() -> Unit) = preferences.update { it.copy(combos = it.combos.toMutableList().apply(edit)) }

    OneUiCardGroup {
        if (!allowed && combos.any { FAVOURITES_APP in it.slots }) {
            OneUiListRow(
                "Allow favourite contacts", summary = "To show your favourites on the car screen and call them. Nothing leaves your phone.",
                onClick = { ask.launch(FAVOURITES_PERMISSIONS) }
            )
        }
        combos.forEachIndexed { i, combo ->
            OneUiListRow(
                combo.slots.joinToString(" + ") { names[it] ?: "Missing app" }, summary = shares(combo),
                showDivider = open != i, onClick = { open = if (open == i) null else i }
            )
            if (open == i) ComboEditor(combo, names, onChange = { new -> change { set(i, new) } }) {
                open = null
                change { removeAt(i) }
            }
        }
        if (combos.size < Combo.MOST) {
            OneUiListRow("Add a combination", summary = "Two or three apps, opened together from the bar at the bottom", showDivider = false) {
                open = combos.size
                change { add(Combo(listOf(Combo.MAP, Combo.MUSIC), 50)) }
            }
        }
    }
}

@Composable
private fun ComboEditor(combo: Combo, names: Map<String, String>, onChange: (Combo) -> Unit, onRemove: () -> Unit) {
    var picking by remember { mutableStateOf<Int?>(null) }
    for (slot in 0..2) {
        val title = when (slot) { 0 -> "Large app"; 1 -> "Second app"; else -> "Third app" }
        OneUiListRow(title, value = combo.slots.getOrNull(slot)?.let { names[it] ?: "Missing app" } ?: "None", showDivider = false, onClick = { picking = slot })
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        for (share in Combo.SHARES) OneUiTickOption("$share%", ticked = combo.share == share) { onChange(combo.copy(share = share)) }
        OneUiTextButton("Remove", onClick = onRemove)
    }
    picking?.let { slot ->
        // An app has one window, so it cannot be in two places.
        val choices = names.filterKeys { it !in combo.slots || it == combo.slots.getOrNull(slot) }.toList()
        AlertDialog(
            onDismissRequest = { picking = null },
            containerColor = OneUi.colors.surface, titleContentColor = OneUi.colors.onSurface,
            title = { Text("Choose an app") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    if (slot == 2) item { OneUiTickRow("None", ticked = combo.slots.size < 3, single = true) { picking = null; onChange(combo.copy(slots = combo.slots.take(2))) } }
                    items(choices, key = { it.first }) { (id, name) ->
                        OneUiTickRow(name, ticked = id == combo.slots.getOrNull(slot), single = true) {
                            picking = null
                            onChange(combo.copy(slots = if (slot < combo.slots.size) combo.slots.toMutableList().apply { set(slot, id) } else combo.slots + id))
                        }
                    }
                }
            },
            confirmButton = { OneUiTextButton("Cancel") { picking = null } }
        )
    }
}

/** Such as 70% · 15% · 15%. */
internal fun shares(combo: Combo): String {
    val others = combo.slots.size - 1
    val rest = 100 - combo.share
    val each = if (rest % others == 0) "${rest / others}" else "${rest / others}.5"
    return (listOf("${combo.share}%") + List(others) { "$each%" }).joinToString(" · ")
}

private val SPECIAL_SLOTS = mapOf(Combo.MAP to "Map app", Combo.MUSIC to "Music app", FAVOURITES_APP to "Favourite contacts")

private suspend fun installedApps(context: Context): Map<String, String> = withContext(Dispatchers.IO) {
    val packages = context.packageManager
    packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { it.activityInfo.packageName to it.loadLabel(packages).toString() }
        .sortedBy { it.second.lowercase() }
        .toMap()
}
