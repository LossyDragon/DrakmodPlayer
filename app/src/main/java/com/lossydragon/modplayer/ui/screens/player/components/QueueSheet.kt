package com.lossydragon.modplayer.ui.screens.player.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.SheetValue.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.*
import androidx.compose.ui.tooling.preview.*
import androidx.compose.ui.unit.*
import com.lossydragon.modplayer.R
import com.lossydragon.modplayer.db.entity.ModuleEntity
import com.lossydragon.modplayer.ui.components.previewModules
import com.lossydragon.modplayer.ui.theme.AppTheme
import kotlinx.collections.immutable.ImmutableList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSheet(
    sheetState: SheetState,
    queue: ImmutableList<ModuleEntity>,
    currentIndex: Int,
    onItemClick: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val listState = rememberLazyListState()

    LaunchedEffect(currentIndex) {
        if (currentIndex in queue.indices) {
            listState.animateScrollToItem(currentIndex)
        }
    }

    PlayerSheet(
        title = stringResource(R.string.title_queue_sheet, queue.size),
        sheetState = sheetState,
        onDismiss = onDismiss,
        content = {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                content = {
                    itemsIndexed(
                        items = queue,
                        // The same file can be queued twice.
                        key = { i, f -> "$i:${f.filePath}" },
                        itemContent = { index, file ->
                            QueueListItem(
                                isCurrentItem = index == currentIndex,
                                index = index,
                                file = file,
                                onItemClick = onItemClick,
                            )
                        }
                    )
                }
            )
        }
    )
}

@Composable
private fun QueueListItem(
    isCurrentItem: Boolean,
    index: Int,
    file: ModuleEntity,
    onItemClick: (Int) -> Unit
) {
    SheetRow(
        text = file.name,
        isCurrent = isCurrentItem,
        onClick = { onItemClick(index) },
        leadingContent = {
            Text(
                text = "${index + 1}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = if (isCurrentItem) {
            {
                Icon(
                    imageVector = Icons.Default.Equalizer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
        supportingContent = {
            Text(
                text = file.type,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview
@Composable
private fun Preview() {
    val sheetState = rememberBottomSheetState(
        initialValue = Expanded,
        enabledValues = setOf(Hidden, Expanded),
    )
    var currentIndex by remember { mutableIntStateOf(3) }
    AppTheme {
        Scaffold { paddingValues ->
            Box(
                modifier = Modifier
                    .padding(paddingValues)
                    .fillMaxSize()
            )
            QueueSheet(
                sheetState = sheetState,
                queue = previewModules,
                currentIndex = currentIndex,
                onItemClick = { currentIndex = it },
                onDismiss = {},
            )
        }
    }
}
