package com.lossydragon.modplayer.ui.screens.downloads.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.res.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.tooling.preview.*
import androidx.compose.ui.unit.*
import com.lossydragon.modplayer.R
import com.lossydragon.modplayer.ui.components.LeadingBadge
import com.lossydragon.modplayer.ui.components.segmentedRowColors
import com.lossydragon.modplayer.ui.theme.AppTheme
import com.lossydragon.modplayer.util.fromHtml

@Composable
internal fun DownloadListItem(
    modifier: Modifier = Modifier,
    text: String,
    supportingText: String? = null,
    trailingText: String? = null,
    leadingText: String? = null,
    leadingIcon: ImageVector? = null,
    segmentedShapes: ListItemShapes,
    onClick: () -> Unit
) {
    SegmentedListItem(
        modifier = modifier,
        onClick = onClick,
        shapes = segmentedShapes,
        colors = segmentedRowColors(),
        leadingContent = when {
            leadingText != null -> {
                { LeadingBadge(text = leadingText) }
            }

            leadingIcon != null -> {
                { LeadingBadge(icon = leadingIcon) }
            }

            else -> null
        },
        content = {
            Text(
                text = text.fromHtml().ifBlank { stringResource(R.string.untitled) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        supportingContent = supportingText?.let {
            {
                Text(
                    text = it.fromHtml(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        trailingContent = trailingText?.let {
            { Text(text = it, style = MaterialTheme.typography.labelSmall) }
        },
    )
}

@Preview
@Composable
private fun ArtistListItem_Preview() {
    AppTheme {
        Surface {
            DownloadListItem(
                text = "Artist Alias",
                segmentedShapes = ListItemDefaults.segmentedShapes(0, 1),
                onClick = {},
            )
        }
    }
}

@Preview
@Composable
private fun ModuleListItem_Preview() {
    AppTheme {
        Surface {
            DownloadListItem(
                text = stringResource(R.string.app_name),
                supportingText = stringResource(R.string.app_name),
                leadingText = "669",
                trailingText = stringResource(R.string.size_kb, 99999),
                segmentedShapes = ListItemDefaults.segmentedShapes(0, 1),
                onClick = {},
            )
        }
    }
}

@Preview
@Composable
private fun SegmentedListItem_Preview() {
    AppTheme {
        Surface {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                content = {
                    repeat(3) { index ->
                        DownloadListItem(
                            text = stringResource(R.string.app_name),
                            supportingText = stringResource(R.string.app_name),
                            leadingText = "669",
                            trailingText = stringResource(R.string.size_kb, 99999),
                            segmentedShapes = ListItemDefaults.segmentedShapes(index, 3),
                            onClick = {},
                        )
                    }
                }
            )
        }
    }
}
