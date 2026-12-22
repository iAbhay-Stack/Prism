package dev.prism

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

internal fun selectionState(group: List<Item>, chosen: Map<String, Unit>): ToggleableState {
    if (chosen.isEmpty() || group.isEmpty()) return ToggleableState.Off
    val first = group.first().uri in chosen
    for (item in group) if ((item.uri in chosen) != first) return ToggleableState.Indeterminate
    return if (first) ToggleableState.On else ToggleableState.Off
}

internal fun toggleGroup(group: List<Item>, chosen: MutableMap<String, Unit>) {
    if (selectionState(group, chosen) == ToggleableState.On) {
        for (item in group) chosen.remove(item.uri)
    } else {
        chosen.putAll(group.associate { it.uri to Unit })
    }
}

@Composable
internal fun GroupHeading(
    label: String, group: List<Item>, chosen: Map<String, Unit>, toggle: () -> Unit,
) {
    val state by remember(group, chosen) { derivedStateOf { selectionState(group, chosen) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Heading(label, Modifier.weight(1f))
        Box(Modifier.size(48.dp)
            .semantics { contentDescription = "Select group $label" }
            .triStateToggleable(state, role = Role.Checkbox, onClick = toggle),
            contentAlignment = Alignment.Center) {
            if (state == ToggleableState.Indeterminate) {
                Box(Modifier.size(22.dp).background(palette.primary, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Spacer(Modifier.size(12.dp, 2.dp).background(palette.onPrimary, CircleShape))
                }
            } else SelectionCircle(state == ToggleableState.On)
        }
    }
}
