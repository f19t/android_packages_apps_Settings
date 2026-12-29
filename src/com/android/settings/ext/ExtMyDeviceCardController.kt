package com.android.settings.ext

import android.app.Activity
import android.app.settings.SettingsEnums
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemProperties
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.View
import android.widget.TextView
import com.android.settings.R
import com.android.settings.core.SubSettingLauncher
import com.android.settings.deviceinfo.aboutphone.MyDeviceInfoFragment
import java.util.concurrent.Executors
import kotlin.math.roundToLong

/**
 * 绑定设置首页顶部的「我的设备」信息卡。
 * 所有数据运行时动态读取，点击进入「关于手机」Bento 页。
 */
object ExtMyDeviceCardController {

    private const val GB = 1_000_000_000L
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun bind(activity: Activity) {
        val card = activity.findViewById<View>(R.id.ext_device_card) ?: return
        val nameView = card.findViewById<TextView>(R.id.ext_device_name)
        val subView = card.findViewById<TextView>(R.id.ext_device_sub)
        val storageView = card.findViewById<TextView>(R.id.ext_device_storage)

        val deviceName = Settings.Global.getString(
            activity.contentResolver,
            Settings.Global.DEVICE_NAME,
        )?.takeIf { it.isNotBlank() } ?: Build.MODEL
        val lineageVer = SystemProperties.get("ro.lineage.build.version")
            .ifBlank { SystemProperties.get("ro.lineage.version") }
            .ifBlank { "24.0" }

        nameView?.text = deviceName
        subView?.text = "Android ${Build.VERSION.RELEASE} · LineageOS $lineageVer"

        card.setOnClickListener {
            SubSettingLauncher(activity)
                .setDestination(MyDeviceInfoFragment::class.java.name)
                .setTitleRes(R.string.about_settings)
                .setSourceMetricsCategory(SettingsEnums.DASHBOARD_SUMMARY)
                .launch()
        }

        if (storageView != null) {
            val appContext = activity.applicationContext
            executor.execute {
                val text = runCatching {
                    val sm = appContext.getSystemService(StorageManager::class.java)
                    val totalBytes = sm?.primaryStorageSize?.takeIf { it > 0L }
                        ?: StatFs(Environment.getDataDirectory().path).totalBytes
                    val availBytes = StatFs(Environment.getDataDirectory().path).availableBytes
                    val usedBytes = (totalBytes - availBytes).coerceAtLeast(0L)
                    val totalGb = (totalBytes.toDouble() / GB).roundToLong().coerceAtLeast(1L)
                    val usedGb = (usedBytes.toDouble() / GB).roundToLong().coerceIn(0L, totalGb)
                    "$usedGb/$totalGb GB"
                }.getOrNull()

                if (text != null) {
                    mainHandler.post {
                        if (!activity.isDestroyed && !activity.isFinishing) {
                            storageView.text = text
                        }
                    }
                }
            }
        }
    }
}
