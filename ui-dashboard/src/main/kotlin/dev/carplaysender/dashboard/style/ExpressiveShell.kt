package dev.carplaysender.dashboard.style

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

class Destination(val label: String, val icon: AppIcon, val badge: Boolean)

/**
 * The frame around a top-level screen in Material 3 Expressive: a large title that collapses, and a
 * short bar at the bottom or, with more room, a rail at the side.
 * @param side shown next to the content when there is room for two columns
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpressiveShell(
    title: String, subtitle: String, destinations: List<Destination>, selected: Int, onSelect: (Int) -> Unit,
    listState: LazyListState, actions: @Composable RowScope.() -> Unit, side: LazyListScope.() -> Unit,
    content: LazyListScope.(sideShown: Boolean) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val expanded = maxWidth >= 840.dp
        Row(Modifier.fillMaxSize()) {
            if (wide) Rail(destinations, selected, expanded, onSelect)
            val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
            Scaffold(
                Modifier.weight(1f).nestedScroll(scroll.nestedScrollConnection),
                containerColor = Style.colors.background,
                topBar = {
                    LargeFlexibleTopAppBar(
                        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        subtitle = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        actions = actions, scrollBehavior = scroll,
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Style.colors.background, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                    )
                },
                bottomBar = {
                    if (!wide) ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        destinations.forEachIndexed { i, it ->
                            ShortNavigationBarItem(i == selected, { onSelect(i) }, icon = { DestinationIcon(it, i == selected) }, label = { Text(it.label) })
                        }
                    }
                }
            ) { insets ->
                val direction = LocalLayoutDirection.current
                val padding = PaddingValues(
                    start = insets.calculateStartPadding(direction) + 16.dp, end = insets.calculateEndPadding(direction) + 16.dp,
                    top = insets.calculateTopPadding() + 8.dp, bottom = insets.calculateBottomPadding() + 24.dp
                )
                if (expanded) {
                    Row(Modifier.fillMaxSize().padding(padding), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        LazyColumn(Modifier.weight(1f).fillMaxHeight(), listState) { content(true) }
                        LazyColumn(Modifier.weight(1f).fillMaxHeight(), content = side)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = padding) { content(false) }
                }
            }
        }
    }
}

@Composable
private fun Rail(destinations: List<Destination>, selected: Int, expanded: Boolean, onSelect: (Int) -> Unit) {
    val state = rememberWideNavigationRailState(if (expanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed)
    LaunchedEffect(expanded) { if (expanded) state.expand() else state.collapse() }
    WideNavigationRail(state = state) {
        destinations.forEachIndexed { i, it ->
            WideNavigationRailItem(
                selected = i == selected, onClick = { onSelect(i) }, icon = { DestinationIcon(it, i == selected) }, label = { Text(it.label) },
                railExpanded = state.targetValue == WideNavigationRailValue.Expanded
            )
        }
    }
}

@Composable
private fun DestinationIcon(destination: Destination, selected: Boolean) {
    BadgedBox(badge = { if (destination.badge) Badge(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = Color.Unspecified) }) {
        Icon(destination.icon.painter(on = selected), null, Modifier.size(24.dp))
    }
}
