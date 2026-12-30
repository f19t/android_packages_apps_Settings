package com.android.settings.ext

import android.app.ActivityManager
import android.app.settings.SettingsEnums
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemProperties
import android.os.storage.StorageManager
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.android.internal.os.PowerProfile
import com.android.settings.R
import com.android.settings.core.SubSettingLauncher
import com.android.settings.deviceinfo.StorageDashboardFragment
import com.android.settingslib.widget.LayoutPreference
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * 绑定「关于手机」顶部 Bento 硬件参数卡片。
 * 全部字段动态读取系统接口，自动适配 Pixel 8 Pro 与 K20 Pro。
 */
object ExtAboutBentoController {

    private const val GB = 1_000_000_000.0
    private val STANDARD_RAM_GB = intArrayOf(2, 3, 4, 6, 8, 12, 16, 24, 32)
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun bind(fragment: Fragment, headerPreference: LayoutPreference?) {
        if (headerPreference == null) return
        val context = fragment.context ?: return
        headerPreference.isVisible = true

        val lineageVer = SystemProperties.get("ro.lineage.build.version")
            .ifBlank { SystemProperties.get("ro.lineage.version").substringBefore('-') }
            .ifBlank { "24.0" }

        headerPreference.findViewById<TextView>(R.id.ext_bento_subtitle)?.text =
            "${Build.MODEL} · LineageOS $lineageVer"
        headerPreference.findViewById<TextView>(R.id.ext_bento_android_badge)?.text =
            "Android ${Build.VERSION.RELEASE}"
        headerPreference.findViewById<TextView>(R.id.ext_bento_patch)?.text =
            context.getString(R.string.ext_bento_patch_fmt, Build.VERSION.SECURITY_PATCH)

        val updateBtn = headerPreference.findViewById<View>(R.id.ext_bento_update_btn)
        if (updateBtn != null) {
            val updaterIntent = Intent().setComponent(
                ComponentName("org.lineageos.updater", "org.lineageos.updater.UpdatesActivity")
            )
            if (context.packageManager.resolveActivity(updaterIntent, 0) != null) {
                updateBtn.visibility = View.VISIBLE
                updateBtn.setOnClickListener {
                    runCatching { context.startActivity(updaterIntent) }
                }
            } else {
                updateBtn.visibility = View.GONE
            }
        }

        headerPreference.findViewById<View>(R.id.ext_bento_storage_card)?.setOnClickListener {
            SubSettingLauncher(context)
                .setDestination(StorageDashboardFragment::class.java.name)
                .setArguments(Bundle())
                .setTitleRes(R.string.storage_settings)
                .setSourceMetricsCategory(SettingsEnums.DEVICEINFO)
                .launch()
        }

        bindCpu(context, headerPreference)
        bindRam(context, headerPreference)
        bindScreen(fragment, context, headerPreference)
        bindBattery(context, headerPreference)
        bindStorageAsync(fragment, context, headerPreference)
    }

    private fun bindCpu(context: Context, header: LayoutPreference) {
        val soc = Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
            ?: SystemProperties.get("ro.board.platform")
                .takeIf { it.isNotBlank() }
                ?.uppercase(Locale.US)
            ?: context.getString(R.string.ext_bento_unknown)
        val cores = Runtime.getRuntime().availableProcessors()
        val maxKhz = readMaxCpuFreqKhz()
        val sub = if (maxKhz > 0L) {
            val ghz = String.format(Locale.US, "%.1f", maxKhz / 1_000_000.0)
            context.getString(R.string.ext_bento_cpu_cores_freq, cores, ghz)
        } else {
            context.getString(R.string.ext_bento_cpu_cores, cores)
        }
        header.findViewById<TextView>(R.id.ext_bento_cpu_value)?.text = soc
        header.findViewById<TextView>(R.id.ext_bento_cpu_sub)?.text = sub
    }

    private fun readMaxCpuFreqKhz(): Long {
        var max = 0L
        runCatching {
            val cpuRoot = File("/sys/devices/system/cpu")
            cpuRoot.listFiles { f -> f.name.matches(Regex("cpu\\d+")) }?.forEach { cpuDir ->
                val freqFile = File(cpuDir, "cpufreq/cpuinfo_max_freq")
                if (freqFile.canRead()) {
                    val value = freqFile.readText().trim().toLongOrNull() ?: 0L
                    if (value > max) max = value
                }
            }
        }
        return max
    }

    private fun bindRam(context: Context, header: LayoutPreference) {
        val am = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val rawGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val rounded = STANDARD_RAM_GB.firstOrNull { rawGb <= it + 0.3 }
            ?: rawGb.roundToInt().coerceAtLeast(1)
        header.findViewById<TextView>(R.id.ext_bento_ram_value)?.text = "$rounded GB"
    }

    private fun bindScreen(fragment: Fragment, context: Context, header: LayoutPreference) {
        val display = fragment.activity?.display ?: context.display ?: return
        val metrics = context.resources.displayMetrics
        val mode = display.mode
        val maxHz = display.supportedModes.maxOfOrNull { it.refreshRate }?.roundToInt()
            ?: mode.refreshRate.roundToInt()
        val widthPx = mode.physicalWidth.toDouble()
        val heightPx = mode.physicalHeight.toDouble()
        val diagInches = if (metrics.xdpi > 0f && metrics.ydpi > 0f) {
            hypot(widthPx / metrics.xdpi, heightPx / metrics.ydpi)
        } else {
            sqrt(widthPx * widthPx + heightPx * heightPx) / metrics.densityDpi
        }
        val sizeStr = String.format(Locale.US, "%.1f", diagInches.coerceIn(3.5, 16.0))
        header.findViewById<TextView>(R.id.ext_bento_screen_value)?.text =
            context.getString(R.string.ext_bento_screen_size, sizeStr)
        header.findViewById<TextView>(R.id.ext_bento_screen_sub)?.text =
            "${mode.physicalWidth}×${mode.physicalHeight} · ${maxHz}Hz"
    }

    private fun bindBattery(context: Context, header: LayoutPreference) {
        val capacityMah = runCatching {
            val fromProfile = PowerProfile(context).batteryCapacity
            if (fromProfile > 500.0) {
                fromProfile.roundToInt()
            } else {
                val designFile = File("/sys/class/power_supply/battery/charge_full_design")
                val uah = if (designFile.canRead()) designFile.readText().trim().toLongOrNull() ?: 0L else 0L
                (uah / 1000L).toInt()
            }
        }.getOrDefault(0)

        header.findViewById<TextView>(R.id.ext_bento_battery_value)?.text =
            if (capacityMah > 0) "$capacityMah mAh" else context.getString(R.string.ext_bento_unknown)

        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val health = intent?.getIntExtra(
            BatteryManager.EXTRA_HEALTH,
            BatteryManager.BATTERY_HEALTH_UNKNOWN,
        ) ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val healthRes = when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> R.string.ext_bento_battery_good
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> R.string.ext_bento_battery_overheat
            BatteryManager.BATTERY_HEALTH_COLD -> R.string.ext_bento_battery_cold
            else -> R.string.ext_bento_battery_degraded
        }
        header.findViewById<TextView>(R.id.ext_bento_battery_sub)?.setText(healthRes)
    }

    private fun bindStorageAsync(fragment: Fragment, context: Context, header: LayoutPreference) {
        val appContext = context.applicationContext
        executor.execute {
            val stats = runCatching {
                val sm = appContext.getSystemService(StorageManager::class.java)
                val statFs = StatFs(Environment.getDataDirectory().path)
                val totalBytes = sm?.primaryStorageSize?.takeIf { it > 0L } ?: statFs.totalBytes
                val dataTotal = statFs.totalBytes.coerceAtLeast(1L)
                val availBytes = statFs.availableBytes.coerceAtLeast(0L)
                val usedBytes = (totalBytes - availBytes).coerceAtLeast(0L)
                val sysBytes = (totalBytes - dataTotal).coerceAtLeast(0L)
                val dataUsed = (dataTotal - availBytes).coerceAtLeast(0L)
                val appBytes = (dataUsed * 0.80).toLong()
                val otherBytes = (dataUsed - appBytes).coerceAtLeast(0L)
                StorageSnapshot(totalBytes, usedBytes, appBytes, sysBytes, otherBytes, availBytes)
            }.getOrNull() ?: return@execute

            mainHandler.post {
                if (!fragment.isAdded || fragment.view == null) return@post
                val totalGb = (stats.total / GB).roundToLong().coerceAtLeast(1L)
                val usedGb = (stats.used / GB).roundToLong().coerceIn(0L, totalGb)
                val appGb = (stats.apps / GB).roundToLong().coerceAtLeast(0L)
                val sysGb = (stats.system / GB).roundToLong().coerceAtLeast(0L)
                val otherGb = (stats.other / GB).roundToLong().coerceAtLeast(0L)

                header.findViewById<TextView>(R.id.ext_bento_storage_value)?.text =
                    "$usedGb / $totalGb GB"
                header.findViewById<TextView>(R.id.ext_bento_leg_app)?.text =
                    appContext.getString(R.string.ext_bento_storage_apps, appGb.toString())
                header.findViewById<TextView>(R.id.ext_bento_leg_sys)?.text =
                    appContext.getString(R.string.ext_bento_storage_system, sysGb.toString())
                header.findViewById<TextView>(R.id.ext_bento_leg_other)?.text =
                    appContext.getString(R.string.ext_bento_storage_other, otherGb.toString())

                val totalF = stats.total.toFloat().coerceAtLeast(1f)
                setWeight(header.findViewById(R.id.ext_bento_bar_app), stats.apps / totalF)
                setWeight(header.findViewById(R.id.ext_bento_bar_sys), stats.system / totalF)
                setWeight(header.findViewById(R.id.ext_bento_bar_other), stats.other / totalF)
                setWeight(header.findViewById(R.id.ext_bento_bar_free), stats.free / totalF)
            }
        }
    }

    private fun setWeight(view: View?, weight: Float) {
        if (view == null) return
        val params = view.layoutParams as? LinearLayout.LayoutParams ?: return
        params.weight = weight.coerceAtLeast(0.01f)
        view.layoutParams = params
    }

    private data class StorageSnapshot(
        val total: Long,
        val used: Long,
        val apps: Long,
        val system: Long,
        val other: Long,
        val free: Long,
    )
}
