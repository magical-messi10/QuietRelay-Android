package app.quietrelay.android

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.quietrelay.android.core.SourcePolicy
import java.util.concurrent.atomic.AtomicBoolean

internal class CachedAppIcon(val image: ImageBitmap?, val byteCount: Int)

/**
 * Bounded process cache for installed Android app launcher icons and labels ONLY.
 * Never stores notification content, or user profile photos.
 * Invalidates automatically on package install/update/remove/change, density/theme/locale
 * configuration changes, and system memory pressure callbacks.
 */
internal object AppVisualCache {
    private const val MAX_ICON_BYTES = 4 * 1024 * 1024 // 4 MB hard cap (~88 icons @ 108px, ~200 @ 72px)
    private const val NEGATIVE_ENTRY_BYTES = 256
    private const val MAX_LABELS = 256
    private const val CORNER_RATIO = 10f / 36f

    private val registered = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val iconCache = object : LruCache<String, CachedAppIcon>(MAX_ICON_BYTES) {
        override fun sizeOf(key: String, value: CachedAppIcon): Int =
            value.byteCount.coerceAtLeast(NEGATIVE_ENTRY_BYTES)
    }
    private val labelCache = LruCache<String, String>(MAX_LABELS)

    @Volatile private var lastDensityDpi = -1
    @Volatile private var lastNightMask = -1
    @Volatile private var lastLocaleTag = ""

    /** Incremented on main thread whenever packages or relevant configuration values change. */
    var version by mutableIntStateOf(0)
        private set

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_REPLACED,
                Intent.ACTION_PACKAGE_CHANGED -> {
                    val pkg = intent.data?.schemeSpecificPart
                    if (pkg.isNullOrBlank()) evictAll() else invalidatePackage(pkg)
                }
            }
        }
    }

    private val componentCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val densityDpi = newConfig.densityDpi
            val nightMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val localeTag = newConfig.locales.toLanguageTags()
            var changed = false
            if (densityDpi != lastDensityDpi || nightMask != lastNightMask) {
                lastDensityDpi = densityDpi
                lastNightMask = nightMask
                iconCache.evictAll()
                changed = true
            }
            if (localeTag != lastLocaleTag) {
                lastLocaleTag = localeTag
                labelCache.evictAll()
                changed = true
            }
            if (changed) bumpVersion()
        }

        override fun onLowMemory() {
            evictAll()
        }

        @Suppress("DEPRECATION")
        override fun onTrimMemory(level: Int) {
            when {
                level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> trimIconsHalf()
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> evictAll()
            }
        }
    }

    fun ensureRegistered(context: Context) {
        if (registered.get()) return
        val app = context.applicationContext ?: return
        if (!registered.compareAndSet(false, true)) return
        val cfg = app.resources.configuration
        lastDensityDpi = cfg.densityDpi
        lastNightMask = cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK
        lastLocaleTag = cfg.locales.toLanguageTags()
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                app.registerReceiver(packageReceiver, filter)
            }
        }
        runCatching { app.registerComponentCallbacks(componentCallbacks) }
    }

    fun iconKey(requestedPkg: String, fallbackPkg: String, dark: Boolean, iconPx: Int): String =
        "$requestedPkg|$fallbackPkg|${if (dark) 1 else 0}|$iconPx"

    fun peekIcon(key: String): CachedAppIcon? = iconCache.get(key)

    fun loadIcon(
        appContext: Context,
        key: String,
        requestedPkg: String,
        fallbackPkg: String,
        iconPx: Int,
        rimArgb: Int,
        strokePx: Float
    ): CachedAppIcon {
        iconCache.get(key)?.let { return it }
        val entry = runCatching {
            val pm = appContext.packageManager
            val drawable = runCatching { pm.getApplicationIcon(requestedPkg) }.getOrElse {
                if (requestedPkg in SourcePolicy.knownSms) return@runCatching CachedAppIcon(null, NEGATIVE_ENTRY_BYTES)
                pm.getApplicationIcon(fallbackPkg)
            }
            renderRoundedIcon(drawable, iconPx, rimArgb, strokePx)
        }.getOrElse { CachedAppIcon(null, NEGATIVE_ENTRY_BYTES) }
        iconCache.put(key, entry)
        return entry
    }

    private fun renderRoundedIcon(
        drawable: android.graphics.drawable.Drawable,
        iconPx: Int,
        rimArgb: Int,
        strokePx: Float
    ): CachedAppIcon {
        val source = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
        val out = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
        try {
            val srcCanvas = Canvas(source)
            drawable.setBounds(0, 0, iconPx, iconPx)
            drawable.draw(srcCanvas)

            val outCanvas = Canvas(out)
            val radius = iconPx * CORNER_RATIO
            val rect = RectF(0f, 0f, iconPx.toFloat(), iconPx.toFloat())
            val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            outCanvas.drawRoundRect(rect, radius, radius, shaderPaint)

            val halfStroke = strokePx * 0.5f
            val rimRect = RectF(halfStroke, halfStroke, iconPx - halfStroke, iconPx - halfStroke)
            val rimRadius = (radius - halfStroke).coerceAtLeast(0f)
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                color = rimArgb
            }
            outCanvas.drawRoundRect(rimRect, rimRadius, rimRadius, rimPaint)
            return CachedAppIcon(out.asImageBitmap(), byteCount = out.byteCount)
        } finally {
            source.recycle()
        }
    }

    fun peekLabel(basePkg: String): String? = labelCache.get(basePkg)

    fun loadLabel(appContext: Context, basePkg: String): String {
        labelCache.get(basePkg)?.let { return it }
        val pm = appContext.packageManager
        val label = runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(basePkg, 0)).toString()
        }.getOrDefault(basePkg)
        labelCache.put(basePkg, label)
        return label
    }

    private fun invalidatePackage(pkg: String) {
        labelCache.remove(pkg)
        val prefix = "$pkg|"
        val mid = "|$pkg|"
        iconCache.snapshot().keys.forEach { key ->
            if (key.startsWith(prefix) || key.contains(mid)) iconCache.remove(key)
        }
        bumpVersion()
    }

    private fun trimIconsHalf() {
        iconCache.trimToSize(MAX_ICON_BYTES / 2)
    }

    private fun evictAll() {
        iconCache.evictAll()
        labelCache.evictAll()
        bumpVersion()
    }

    private fun bumpVersion() {
        if (Looper.myLooper() == Looper.getMainLooper()) version++
        else mainHandler.post { version++ }
    }
}
