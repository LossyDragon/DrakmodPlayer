package com.lossydragon.modplayer.player

import android.content.Context
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart

/** True while Android Auto is projecting to a head unit. Starts false until the lookup answers. */
internal fun Context.carProjectionFlow(): Flow<Boolean> = callbackFlow {
    val type = CarConnection(applicationContext).type
    val observer = Observer<Int> { trySend(it == CarConnection.CONNECTION_TYPE_PROJECTION) }
    type.observeForever(observer)
    awaitClose { type.removeObserver(observer) }
}
    .flowOn(Dispatchers.Main.immediate)
    .onStart { emit(false) }
    .distinctUntilChanged()
