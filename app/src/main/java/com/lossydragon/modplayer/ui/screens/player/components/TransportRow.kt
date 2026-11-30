package com.lossydragon.modplayer.ui.screens.player.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.*
import androidx.compose.ui.tooling.preview.*
import androidx.compose.ui.unit.*
import com.lossydragon.modplayer.R
import com.lossydragon.modplayer.player.PlaybackStatus
import com.lossydragon.modplayer.ui.theme.AppTheme

@Composable
internal fun TransportRow(
    status: PlaybackStatus,
    hasNext: Boolean,
    hasPrev: Boolean,
    onStop: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    onQueueSheet: () -> Unit
) {
    Row(
        modifier = modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportButton(Icons.Default.Stop, R.string.desc_stop_button, 24.dp, onStop)
        TransportButton(Icons.Default.SkipPrevious, R.string.desc_previous, 32.dp, onPrev, hasPrev)

        FloatingActionButton(
            onClick = onPlayPause,
            content = {
                val playing = status == PlaybackStatus.PLAYING
                Icon(
                    imageVector = if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = stringResource(
                        if (playing) R.string.desc_pause else R.string.play
                    ),
                )
            }
        )

        TransportButton(Icons.Default.SkipNext, R.string.desc_next, 32.dp, onNext, hasNext)
        TransportButton(
            icon = Icons.AutoMirrored.Filled.QueueMusic,
            description = R.string.desc_open_queue,
            size = 24.dp,
            onClick = onQueueSheet
        )
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    @StringRes description: Int,
    size: Dp,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        content = {
            Icon(
                imageVector = icon,
                contentDescription = stringResource(description),
                modifier = Modifier.size(size),
            )
        }
    )
}

@Preview
@Composable
private fun Preview() {
    AppTheme {
        Surface {
            TransportRow(
                status = PlaybackStatus.PLAYING,
                hasNext = false,
                hasPrev = true,
                onStop = {},
                onPrev = {},
                onPlayPause = {},
                onNext = {},
                onQueueSheet = {},
            )
        }
    }
}
