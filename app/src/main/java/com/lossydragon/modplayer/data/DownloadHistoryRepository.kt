package com.lossydragon.modplayer.data

import com.lossydragon.modplayer.db.dao.DownloadHistoryDao
import com.lossydragon.modplayer.db.entity.DownloadHistoryEntity
import com.lossydragon.modplayer.model.Module
import kotlinx.coroutines.flow.Flow

class DownloadHistoryRepository(private val dao: DownloadHistoryDao) {

    fun getAllFlow(): Flow<List<DownloadHistoryEntity>> =
        dao.getAllFlow(DownloadHistoryDao.HISTORY_LIMIT)

    suspend fun add(module: Module) =
        dao.upsertAndPrune(historyEntityOf(module), DownloadHistoryDao.HISTORY_LIMIT)

    suspend fun clear() = dao.clearAll()
}

private fun historyEntityOf(module: Module) = DownloadHistoryEntity(
    id = module.id,
    filename = module.filename,
    songTitle = module.songtitle,
    format = module.format,
    bytes = module.bytes,
    artist = module.artist,
    viewedAt = System.currentTimeMillis(),
)
