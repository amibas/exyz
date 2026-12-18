package net.exyz.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Site

internal object Native {
    init { System.loadLibrary("exyz_bridge") }

    @Throws(java.io.IOException::class)
    external fun request(
        site: String,
        action: String,
        arg: String,
        page: Int,
        username: String,
        key: String,
        limit: Int = 0,
    ): String
}

internal object NativeClient {
    private val blepLane = BlepRequestLane()

    suspend fun request(
        site: Site,
        action: String,
        arg: String,
        page: Int,
        username: String,
        key: String,
        limit: Int = 0,
        isCurrent: () -> Boolean = { true },
    ): String = withContext(Dispatchers.IO) {
        fun send(): String {
            if (!isCurrent()) throw kotlinx.coroutines.CancellationException()
            return Native.request(site.id, action, arg, page, username, key, limit)
        }
        if (site == Site.BLEP) blepLane.dispatch { send() } else send()
    }
}

/** Cancel waiting coroutines before they enter the blocking native client. */
internal class BlepRequestLane {
    private val lane = Mutex()
    private var lastDispatchNanos = 0L

    suspend fun <T> dispatch(send: suspend () -> T): T = lane.withLock {
        if (lastDispatchNanos != 0L) {
            val elapsedMs = (System.nanoTime() - lastDispatchNanos) / 1_000_000L
            if (elapsedMs < 1_000L) delay(1_000L - elapsedMs)
        }
        currentCoroutineContext().ensureActive()
        lastDispatchNanos = System.nanoTime()
        send()
    }
}
