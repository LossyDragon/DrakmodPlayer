package com.lossydragon.modplayer.ui.components

import com.lossydragon.modplayer.db.entity.ModuleEntity
import kotlinx.collections.immutable.persistentListOf

/** Sample modules for @Preview composables. */
internal val previewModules = persistentListOf(
    ModuleEntity(
        filePath = "content://preview/1",
        filename = "a_journey_into_sound.far",
        fileExtension = "far",
        fileSize = 123_456L,
        moduleName = "A Journey Into Sound",
        moduleType = "Farandole Composer",
    ),
    ModuleEntity(
        filePath = "content://preview/2",
        filename = "aegis_-_beneath_the_fallen_stars.it",
        fileExtension = "it",
        fileSize = 1_820_792L,
        moduleName = "Beneath the Fallen Stars",
        moduleType = "Impulse Tracker",
    ),
    ModuleEntity(
        filePath = "content://preview/3",
        filename = "alpharapii.mod",
        fileExtension = "mod",
        fileSize = 45_678L,
        moduleName = "alpharapii",
        moduleType = "Amiga Protracker/Compatible",
    ),
    ModuleEntity(
        filePath = "content://preview/4",
        filename = "chiptune_no_184.mod",
        fileExtension = "mod",
        fileSize = 6_658L,
        moduleName = "Chiptune No. 184",
        moduleType = "Amiga Protracker/Compatible",
    ),
)
