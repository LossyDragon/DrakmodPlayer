package com.lossydragon.modplayer.ui.screens.preferences.components

import androidx.annotation.StringRes
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.alorma.compose.settings.ui.expressive.SettingsMenuLink
import kotlinx.collections.immutable.ImmutableList

/** A settings row that opens a [SingleChoiceAlertDialog] titled after the setting. */
@Composable
internal fun ChoicePreference(
    @StringRes title: Int,
    subtitle: String,
    items: ImmutableList<PreferenceItem>,
    selectedKey: String,
    onSelected: (String) -> Unit,
    colors: ListItemColors,
    shapes: ListItemShapes,
    action: String? = null
) {
    var isShowing by remember { mutableStateOf(false) }
    if (isShowing) {
        SingleChoiceAlertDialog(
            title = title,
            selectedItemKey = selectedKey,
            items = items,
            onItemSelected = { key ->
                isShowing = false
                key?.let(onSelected)
            },
        )
    }

    SettingsMenuLink(
        title = { Text(text = stringResource(title)) },
        subtitle = { Text(text = subtitle) },
        action = action?.let { { Text(text = it) } },
        colors = colors,
        shapes = shapes,
        onClick = { isShowing = true },
    )
}

/** Title of the item with [key], or null for an unknown stored value. */
@StringRes
internal fun ImmutableList<PreferenceItem>.titleOf(key: String): Int? =
    find { it.key == key }?.title
