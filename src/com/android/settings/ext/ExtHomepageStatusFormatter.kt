package com.android.settings.ext

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RoundRectShape
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.android.settings.R
import com.android.settings.applications.InstalledAppCounter
import com.android.settingslib.widget.AdaptiveIconShapeDrawable
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * 统一打磨系统设置首页条目：
 * 1. 将 AdaptiveIconShapeDrawable 圆形底转为 36×36 (r=12dp) 圆角矩形；
 * 2. 隐藏冗长的双行摘要，右侧展示精炼状态值与箭头。
 */
object ExtHomepageStatusFormatter {

    private const val EXT_SETTINGS_PKG = "org.f19t.settings"
    private const val EXT_MASTER_KEY = "ext_features_enabled"
    private const val CACHE_TTL_MS = 30_000L

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var cachedAppCount: Int = -1
    @Volatile private var cachedAppCountAt: Long = 0L
    @Volatile private var loadingAppCount: Boolean = false

    @JvmStatic
    fun bindHomepageRow(preference: Preference?, holder: PreferenceViewHolder) {
        if (preference == null) return
        val context = holder.itemView.context

        // 将圆形底替换为 1/3 边长圆角矩形（36dp -> 12dp 圆角），并保持颜色滤镜与居中边界
        val iconView = holder.findViewById(android.R.id.icon) as? ImageView
        replaceAdaptiveBackground(context, iconView)
        applySquareBackground(context, iconView)

        // 隐藏首页条目默认双行摘要，保持单行卡片节奏
        (holder.findViewById(android.R.id.summary) as? TextView)?.visibility = View.GONE

        val rightValueView = holder.findViewById(R.id.ext_right_value) as? TextView
        val chevronView = holder.findViewById(R.id.ext_chevron) as? ImageView
        chevronView?.visibility = View.VISIBLE
        if (rightValueView == null) return
        rightValueView.setTag(R.id.ext_right_value, preference.key)

        val value = resolveShortValue(context, preference, rightValueView)
        if (value.isNullOrBlank()) {
            rightValueView.text = ""
            rightValueView.visibility = View.GONE
        } else {
            rightValueView.text = value
            rightValueView.visibility = View.VISIBLE
        }
    }

    private fun resolveShortValue(
        context: Context,
        preference: Preference,
        target: TextView,
    ): String? {
        // 注入的玩机设置入口
        if (preference.intent?.component?.packageName == EXT_SETTINGS_PKG) {
            val enabled = Settings.Secure.getInt(context.contentResolver, EXT_MASTER_KEY, 1) != 0
            return context.getString(if (enabled) R.string.ext_state_on else R.string.ext_state_off)
        }

        return when (preference.key) {
            "top_level_network" -> networkState(context)
            "top_level_connected_devices" -> {
                val adapter: BluetoothAdapter? =
                    context.getSystemService(BluetoothManager::class.java)?.adapter
                if (adapter != null) {
                    context.getString(
                        // 只写“已开启”看不出指的是蓝牙
                        if (adapter.isEnabled) R.string.ext_bluetooth_on
                        else R.string.ext_bluetooth_off
                    )
                } else {
                    null
                }
            }
            "top_level_display" -> {
                val display: Display? = context.display
                val hz = display?.mode?.refreshRate?.roundToInt() ?: 0
                if (hz > 0) "$hz Hz" else null
            }
            "top_level_sound" -> {
                val audio = context.getSystemService(AudioManager::class.java)
                when (audio?.ringerMode) {
                    AudioManager.RINGER_MODE_NORMAL -> context.getString(R.string.ext_ringer_normal)
                    AudioManager.RINGER_MODE_VIBRATE -> context.getString(R.string.ext_ringer_vibrate)
                    AudioManager.RINGER_MODE_SILENT -> context.getString(R.string.ext_ringer_silent)
                    else -> null
                }
            }
            "top_level_battery" -> {
                val bm = context.getSystemService(BatteryManager::class.java)
                val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (level in 0..100) "$level%" else firstSegment(preference.summary)
            }
            "top_level_storage" -> {
                val summary = preference.summary?.toString().orEmpty()
                val pct = Regex("""\d{1,3}%""").find(summary)?.value
                pct ?: firstSegment(summary)
            }
            "top_level_apps" -> {
                val now = System.currentTimeMillis()
                if (cachedAppCount >= 0 && now - cachedAppCountAt < CACHE_TTL_MS) {
                    context.getString(R.string.ext_apps_count, cachedAppCount)
                } else {
                    loadAppCountAsync(context.applicationContext, target)
                    if (cachedAppCount >= 0) {
                        context.getString(R.string.ext_apps_count, cachedAppCount)
                    } else {
                        null
                    }
                }
            }
            "top_level_location" -> {
                val enabled = Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.LOCATION_MODE,
                    Settings.Secure.LOCATION_MODE_OFF,
                ) != Settings.Secure.LOCATION_MODE_OFF
                context.getString(if (enabled) R.string.ext_state_on else R.string.ext_state_off)
            }
            else -> null
        }
    }

    /** 显示实际连接状态。摘要文字是固定的功能列表，取第一段会一直显示“移动网络”。 */
    private fun networkState(context: Context): String {
        val airplane =
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        return context.getString(
            when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ->
                    R.string.ext_net_wifi
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ->
                    R.string.ext_net_mobile
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true ->
                    R.string.ext_net_ethernet
                airplane -> R.string.ext_net_airplane
                else -> R.string.ext_net_none
            }
        )
    }

    /**
     * 底板统一成圆角方形，与玩机设置里的图标一致。
     *
     * 直接取图标边缘的颜色铺一层圆角方形，不依赖底板用的是哪种 Drawable。
     */
    private fun applySquareBackground(context: Context, iconView: ImageView?) {
        val icon = iconView?.drawable ?: return
        val size = context.resources.getDimensionPixelSize(R.dimen.dashboard_tile_image_size)
        val oldBounds = Rect(icon.bounds)
        val sample = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, size, size)
        // 个别应用的图标是硬件位图，不能画到普通画布上，这时保持原样
        val drawn = runCatching { icon.draw(Canvas(sample)) }.isSuccess
        icon.bounds = oldBounds
        val edge = if (drawn) sample.getPixel(size / 2, size / 12) else Color.TRANSPARENT
        sample.recycle()
        iconView.background =
            if (Color.alpha(edge) == 255) {
                GradientDrawable().apply {
                    cornerRadius = size / 3f
                    setColor(edge)
                }
            } else {
                null
            }
    }

    private fun firstSegment(raw: CharSequence?): String? {
        val text = raw?.toString()?.trim().orEmpty()
        if (text.isEmpty() || text.length > 28) return null
        val segment = text.split(",", "，", "、", "·", "\n").firstOrNull()?.trim().orEmpty()
        return segment.takeIf { it.isNotEmpty() && it.length <= 16 }
    }

    private fun replaceAdaptiveBackground(context: Context, iconView: ImageView?) {
        val drawable = iconView?.drawable as? LayerDrawable ?: return
        var hasAdaptiveBg = false
        for (i in 0 until drawable.numberOfLayers) {
            if (drawable.getDrawable(i) is AdaptiveIconShapeDrawable) {
                hasAdaptiveBg = true
                break
            }
        }
        if (!hasAdaptiveBg) return

        val sizePx = context.resources.getDimensionPixelSize(R.dimen.dashboard_tile_image_size)
        val radius = sizePx / 3f
        val radii = FloatArray(8) { radius }
        val mutated = drawable.mutate() as? LayerDrawable ?: return

        for (i in 0 until mutated.numberOfLayers) {
            val layer = mutated.getDrawable(i)
            if (layer is AdaptiveIconShapeDrawable) {
                val oldBounds = Rect(layer.bounds)
                val shape = ShapeDrawable(RoundRectShape(radii, null, null)).apply {
                    intrinsicWidth = sizePx
                    intrinsicHeight = sizePx
                    paint.isAntiAlias = true
                    // 同时复制 paint.color 和 colorFilter：AdaptiveIcon.setBackgroundColor 使用 SRC_ATOP ColorFilter
                    paint.color = layer.paint.color
                    colorFilter = layer.colorFilter
                    alpha = layer.alpha
                    bounds = if (!oldBounds.isEmpty) oldBounds else Rect(0, 0, sizePx, sizePx)
                }
                mutated.setDrawable(i, shape)
                mutated.setLayerSize(i, sizePx, sizePx)
                mutated.setLayerGravity(i, Gravity.CENTER)
                break
            }
        }

        // 确保前景层对称居中，避免 LayerDrawable intrinsicSize 收缩引发右下偏移与裁切
        val fgSize = context.resources.getDimensionPixelSize(
            R.dimen.dashboard_tile_foreground_image_size
        )
        val inset = context.resources.getDimensionPixelSize(
            R.dimen.dashboard_tile_foreground_image_inset
        )
        for (i in 0 until mutated.numberOfLayers) {
            if (mutated.getDrawable(i) !is ShapeDrawable) {
                if (mutated.getLayerInsetStart(i) > 0 || mutated.getLayerInsetTop(i) > 0) {
                    mutated.setLayerSize(i, fgSize, fgSize)
                    mutated.setLayerInsetRelative(i, inset, inset, inset, inset)
                    mutated.setLayerGravity(i, Gravity.CENTER)
                }
            }
        }

        if (mutated !== drawable) {
            iconView.setImageDrawable(mutated)
        } else {
            mutated.setBounds(0, 0, sizePx, sizePx)
            mutated.invalidateSelf()
            iconView.invalidate()
        }
    }

    private fun loadAppCountAsync(appContext: Context, target: TextView) {
        if (loadingAppCount) return
        loadingAppCount = true
        executor.execute {
            try {
                val pm = appContext.packageManager
                val flags = PackageManager.ApplicationInfoFlags.of(
                    (PackageManager.MATCH_DISABLED_COMPONENTS
                        or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS).toLong()
                )
                val count = pm.getInstalledApplications(flags).count { info ->
                    info.packageName != null && InstalledAppCounter.includeInCount(
                        InstalledAppCounter.IGNORE_INSTALL_REASON,
                        pm,
                        info,
                    )
                }
                cachedAppCount = count
                cachedAppCountAt = System.currentTimeMillis()
                mainHandler.post {
                    if (target.isAttachedToWindow &&
                        target.getTag(R.id.ext_right_value) == "top_level_apps"
                    ) {
                        target.text = appContext.getString(R.string.ext_apps_count, count)
                        target.visibility = View.VISIBLE
                    }
                }
            } catch (_: Throwable) {
                // 忽略异常，保留空值
            } finally {
                loadingAppCount = false
            }
        }
    }
}
