package com.android.settings.ext

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RoundRectShape
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.android.settings.R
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

        // 将圆形底替换为 1/3 边长圆角矩形（36dp -> 12dp 圆角）
        val iconView = holder.findViewById(android.R.id.icon) as? ImageView
        val drawable = iconView?.drawable
        if (drawable is LayerDrawable) {
            for (i in 0 until drawable.numberOfLayers) {
                if (drawable.getDrawable(i) is AdaptiveIconShapeDrawable) {
                    val radius = context.resources.displayMetrics.density * 12f
                    val radii = FloatArray(8) { radius }
                    val shape = ShapeDrawable(RoundRectShape(radii, null, null))
                    val color = (drawable.getDrawable(i) as AdaptiveIconShapeDrawable).paint.color
                    shape.paint.color = color
                    drawable.setDrawable(i, shape)
                    break
                }
            }
        }

        // 隐藏首页条目默认双行摘要，保持单行卡片节奏
        (holder.findViewById(android.R.id.summary) as? TextView)?.visibility = View.GONE

        val rightValueView = holder.findViewById(R.id.ext_right_value) as? TextView
        val chevronView = holder.findViewById(R.id.ext_chevron) as? ImageView
        chevronView?.visibility = View.VISIBLE
        if (rightValueView == null) return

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
            val enabled = Settings.Secure.getInt(context.contentResolver, EXT_MASTER_KEY, 0) == 1
            return context.getString(if (enabled) R.string.ext_state_on else R.string.ext_state_off)
        }

        return when (preference.key) {
            "top_level_network" -> firstSegment(preference.summary)
            "top_level_connected_devices" -> {
                val adapter: BluetoothAdapter? =
                    context.getSystemService(BluetoothManager::class.java)?.adapter
                if (adapter != null) {
                    context.getString(
                        if (adapter.isEnabled) R.string.ext_state_on else R.string.ext_state_off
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

    private fun firstSegment(raw: CharSequence?): String? {
        val text = raw?.toString()?.trim().orEmpty()
        if (text.isEmpty() || text.length > 28) return null
        val segment = text.split(",", "，", "、", "·", "\n").firstOrNull()?.trim().orEmpty()
        return segment.takeIf { it.isNotEmpty() && it.length <= 16 }
    }

    private fun loadAppCountAsync(appContext: Context, target: TextView) {
        if (loadingAppCount) return
        loadingAppCount = true
        executor.execute {
            try {
                val pm = appContext.packageManager
                val count = pm.getInstalledApplications(0).count { info ->
                    (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                }
                cachedAppCount = count
                cachedAppCountAt = System.currentTimeMillis()
                mainHandler.post {
                    if (target.isAttachedToWindow) {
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
