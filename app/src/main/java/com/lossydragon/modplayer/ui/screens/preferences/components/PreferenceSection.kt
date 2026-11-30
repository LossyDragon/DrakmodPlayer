package com.lossydragon.modplayer.ui.screens.preferences.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.alorma.compose.settings.ui.expressive.SettingsGroup
import com.lossydragon.modplayer.R
import com.lossydragon.modplayer.ui.theme.AppTheme

@Composable
internal fun PreferenceSection(
    @StringRes title: Int,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    SettingsGroup(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        enabled = enabled,
        title = {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        content = content
    )
}

@Preview
@Composable
private fun Preview() {
    AppTheme {
        Surface {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PreferenceSection(title = R.string.confirm, enabled = true, content = {})
                PreferenceSection(title = R.string.confirm, enabled = false, content = {})
            }
        }
    }
}
