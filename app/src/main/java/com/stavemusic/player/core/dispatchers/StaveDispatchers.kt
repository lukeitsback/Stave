package com.stavemusic.player.core.dispatchers

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Dedicated bounded CoroutineDispatchers for disk I/O, database access, and network file transfers.
 * Prevents starvation of the default shared [Dispatchers.IO] thread pool during intensive disk writes.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
object StaveDispatchers {
    /** Bounded to 4 threads for SQLite Room transactions. */
    val Database: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4)

    /** Bounded to 2 threads for large media cache and audio file writing. */
    val MediaDiskIO: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2)

    /** Bounded to 3 threads for background file downloading in WorkManager. */
    val NetworkDownload: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(3)
}
