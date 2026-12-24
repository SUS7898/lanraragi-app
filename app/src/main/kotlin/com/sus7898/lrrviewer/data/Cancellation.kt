package com.sus7898.lrrviewer.data

import kotlinx.coroutines.CancellationException

/** [runCatching] for suspend calls: a cancelled coroutine ends here instead of going on as if the call had failed. */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
