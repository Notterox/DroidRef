package com.xiaopo.flying.sticker

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The decoded levels of [BoardImage]s that aren't kept in memory always: a cache bounded by
 * memory, filled by background decodes. Call everything except [decodeNow] on the main thread.
 */
object ImageLevels {
    private const val MB = 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(192 * MB) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Keys being decoded or waiting to be. */
    private val pending = HashSet<String>()

    /** The draw pass that last wanted each pending key; work nobody wants any more is skipped. */
    private val lastWanted = ConcurrentHashMap<String, Int>()

    @Volatile
    private var frame = 0

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Runnable>()

    /** Two decoders, newest request first: what was just scrolled to matters most. */
    private val decoder = ThreadPoolExecutor(
        2, 2, 30, TimeUnit.SECONDS,
        object : LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable) = offerFirst(e)
        }
    ).apply { allowCoreThreadTimeOut(true) }

    /** Levels this large are dropped soon after they stop being drawn, not only when the cache fills. */
    private const val BIG_BYTES = 4 * MB
    private const val BIG_UNUSED_MS = 3000L

    /** When each cached level was last drawn (uptime ms), and in which draw pass. */
    private val lastUsed = HashMap<String, Long>()
    private val lastUsedFrame = HashMap<String, Int>()
    private var trimScheduled = false
    private val trimTask = Runnable {
        trimScheduled = false
        trimUnused()
    }
    private var callbacksRegistered = false

    /**
     * Sizes the cache for this device (a sixteenth of its memory, between 64 and 256 MB) and
     * empties it when the system is short of memory or the app goes to the background.
     */
    fun configure(context: Context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val budget = (info.totalMem / 16).coerceIn(64L * MB, 256L * MB).toInt()
        if (budget != cache.maxSize()) cache.resize(budget)
        if (!callbacksRegistered) {
            callbacksRegistered = true
            context.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    // Previews stay; anything sharper is decoded again when next needed.
                    @Suppress("DEPRECATION") // RUNNING_LOW is still sent before API 34
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear()
                }

                override fun onConfigurationChanged(newConfig: Configuration) {}

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = clear()
            })
        }
    }

    /** Drops every cached level (previews live on their images and stay). */
    fun clear() {
        cache.evictAll()
        lastUsed.clear()
        lastUsedFrame.clear()
    }

    /** [listener] runs (on the main thread) whenever a level finishes decoding. */
    fun addListener(listener: Runnable) = listeners.add(listener)

    fun removeListener(listener: Runnable) = listeners.remove(listener)

    /** Marks the start of a draw pass; requests not repeated since the last pass may be dropped. */
    fun nextFrame() {
        frame++
    }

    internal fun get(image: BoardImage, level: Int): Bitmap? {
        val key = image.key(level)
        return cache.get(key)?.also {
            lastUsed[key] = SystemClock.uptimeMillis()
            lastUsedFrame[key] = frame
        }
    }

    internal fun put(image: BoardImage, level: Int, bitmap: Bitmap) = put(image.key(level), bitmap)

    private fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
        lastUsed[key] = SystemClock.uptimeMillis()
        if (bitmap.allocationByteCount >= BIG_BYTES) scheduleTrim()
    }

    private fun scheduleTrim() {
        if (trimScheduled) return
        trimScheduled = true
        main.postDelayed(trimTask, BIG_UNUSED_MS)
    }

    /**
     * Drops big levels not drawn lately: zoomed out or scrolled away, they're only memory.
     * What the last draw pass used stays, however long ago that was: it's what's on screen.
     */
    private fun trimUnused() {
        val now = SystemClock.uptimeMillis()
        var bigLeft = false
        for ((key, bitmap) in cache.snapshot()) {
            if (bitmap.allocationByteCount < BIG_BYTES) continue
            val onScreen = lastUsedFrame[key] == frame
            if (!onScreen && now - (lastUsed[key] ?: 0L) >= BIG_UNUSED_MS) cache.remove(key) else bigLeft = true
        }
        val keys = cache.snapshot().keys
        lastUsed.keys.retainAll(keys)
        lastUsedFrame.keys.retainAll(keys)
        if (bigLeft) scheduleTrim()
    }

    /** Decodes [level] of [image] in the background, unless it's cached or already on its way. */
    internal fun request(image: BoardImage, level: Int) {
        val key = image.key(level)
        lastWanted[key] = frame
        if (!pending.add(key)) return
        decoder.execute {
            // Skip it if the board has moved on: no draw since the one before last wanted it.
            val wanted = (lastWanted[key] ?: Int.MIN_VALUE) >= frame - 1
            val bitmap = if (wanted) decode(image, level) else null
            main.post {
                pending.remove(key)
                lastWanted.remove(key)
                if (bitmap != null) {
                    put(key, bitmap)
                    listeners.forEach { it.run() }
                }
            }
        }
    }

    /** Decodes [level] of [image] on this thread and caches it. */
    internal fun decodeNow(image: BoardImage, level: Int): Bitmap? =
        decode(image, level)?.also { bitmap -> main.post { put(image.key(level), bitmap) } }

    private fun decode(image: BoardImage, level: Int): Bitmap? {
        val size = image.levelSize(level)
        val bitmap = ImageCodec.decode(image.bytes, size)
        if (bitmap == null) Timber.w("Couldn't decode level %d (%dx%d) of %s", level, size.width, size.height, image.sha256)
        return bitmap
    }
}
