package com.lossydragon.modplayer.player

import android.app.Application
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.lossydragon.modplayer.db.entity.ModuleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaItemExtrasTest {

    private fun itemWith(extras: Bundle?) = MediaItem.Builder()
        .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
        .build()

    @Test
    fun `every field survives the round trip`() {
        val entity = ModuleEntity(
            id = 7,
            filename = "a \"quoted\" name.it",
            fileExtension = "it",
            filePath = "content://mods/a%20b.it",
            parentPath = "content://mods",
            fileSize = 4_242L,
            isDirectory = true,
            isValidModule = true,
            moduleName = "Zed",
            moduleType = "Impulse Tracker",
        )
        assertEquals(entity, MediaItemExtras.moduleFrom(itemWith(MediaItemExtras.of(entity))))
    }

    @Test
    fun `items without a usable module yield null`() {
        assertNull(MediaItemExtras.moduleFrom(itemWith(null)))
        assertNull(MediaItemExtras.moduleFrom(itemWith(Bundle())))
        assertNull(MediaItemExtras.moduleFrom(itemWith(MediaItemExtras.of(ModuleEntity()))))
        val garbage = MediaItemExtras.of(ModuleEntity(filePath = "content://mods/a.it")).apply {
            keySet().toList().forEach { putString(it, "{not json") }
        }
        assertNull(MediaItemExtras.moduleFrom(itemWith(garbage)))
    }
}
