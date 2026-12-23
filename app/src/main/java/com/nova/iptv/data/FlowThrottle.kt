package com.nova.iptv.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transform

/**
 * At most one value per [periodMs]. Placed directly on a Room query, it also stops Room from running
 * the query again in between, so a running sync does not reload every visible list continuously.
 */
fun <T> Flow<T>.throttled(periodMs: Long = 2_000): Flow<T> = transform {
    emit(it)
    delay(periodMs)
}
