package com.jingshibang.crawler.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.min
import kotlin.random.Random

class StopCrawlError(
    message: String,
    val status: Int? = null,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message)

class HttpStatusError(
    message: String,
    val status: Int,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message)

class RequestScheduler(
    private val minDelayMs: Long = 800L,
    private val maxDelayMs: Long = 1500L,
    private val retries: Int = 2,
) {
    private val mutex = Mutex()
    private var lastRequestAt: Long = 0L

    private suspend fun pace() {
        val span = (maxDelayMs - minDelayMs).coerceAtLeast(0L)
        val target = minDelayMs + (if (span > 0L) (Random.nextDouble() * span).toLong() else 0L)
        val now = System.currentTimeMillis()
        val wait = (lastRequestAt + target - now).coerceAtLeast(0L)
        if (wait > 0L) {
            delay(wait)
        }
        lastRequestAt = System.currentTimeMillis()
    }

    suspend fun <T> run(
        classify: ((Throwable) -> Pair<Int?, Long?>)? = null,
        operation: suspend () -> T,
    ): T = mutex.withLock {
        var lastError: Throwable? = null
        for (attempt in 0..retries) {
            pace()
            try {
                return@withLock operation()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (error is StopCrawlError) throw error
                lastError = error
                val (status, retryAfter) = classify?.invoke(error) ?: (null to null)
                when (status) {
                    403 -> throw StopCrawlError("403 received; crawl stopped", 403)
                    429 -> throw StopCrawlError("429 received; crawl stopped", 429, retryAfter)
                    401 -> throw StopCrawlError("Authentication expired; crawl stopped", 401)
                }
                if (attempt >= retries) break
                val backoffMs = min(30_000L, 1_000L * (1L shl attempt))
                delay(backoffMs)
            }
        }
        throw lastError ?: IllegalStateException("Scheduler failed without error")
    }
}
