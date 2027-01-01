/*
 * Copyright (C) 2026 f19t
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.settings.spa.app.appinfo

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.android.settingslib.spa.widget.preference.Preference
import com.android.settingslib.spa.widget.preference.PreferenceModel
import com.android.settingslib.spaprivileged.model.app.installed
import com.android.settingslib.spaprivileged.model.app.userId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "AppPushPreference"
private const val EXT_SETTINGS_PACKAGE = "org.f19t.settings"
private const val ACTION_PUSH_APP = "org.f19t.settings.action.PUSH_APP"
private val PUSH_URI: Uri = Uri.parse("content://org.f19t.settings.push")

/** 与 ExtSettings 的提醒文字颜色相同。 */
private val WarningLight = Color(0xFFB4540A)
private val WarningDark = Color(0xFFFFB066)

private class PushInfo(val title: String, val summary: String, val warning: Boolean)

/**
 * 应用用哪种方式接收推送。文字和点开后的页面都由玩机设置（ExtSettings）提供，这里只显示。
 *
 * 系统应用、没有安装玩机设置，或者系统不包含推送功能时不显示。
 */
@Composable
fun AppPushPreference(app: ApplicationInfo) {
    if (!app.installed) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var info by remember(app) { mutableStateOf<PushInfo?>(null) }
    // 从“消息推送”页改完返回时要更新
    LaunchedEffect(app, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            info = withContext(Dispatchers.IO) { queryPushInfo(context, app) }
        }
    }
    val current = info ?: return
    val warningColor = if (isSystemInDarkTheme()) WarningDark else WarningLight
    Preference(
        object : PreferenceModel {
            override val title = current.title
            override val summary: () -> CharSequence = {
                if (current.warning) {
                    AnnotatedString(current.summary, SpanStyle(color = warningColor))
                } else {
                    current.summary
                }
            }
            override val onClick = { startPushSettings(context, app) }
        }
    )
}

private fun queryPushInfo(context: Context, app: ApplicationInfo): PushInfo? =
    try {
        val uri =
            PUSH_URI.buildUpon()
                .appendPath(app.userId.toString())
                .appendPath(app.packageName)
                .build()
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            PushInfo(
                title = cursor.getString(cursor.getColumnIndexOrThrow("title")),
                summary = cursor.getString(cursor.getColumnIndexOrThrow("summary")),
                warning = cursor.getInt(cursor.getColumnIndexOrThrow("warning")) == 1,
            )
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Failed to load push info of ${app.packageName}", e)
        null
    }

private fun startPushSettings(context: Context, app: ApplicationInfo) {
    context.startActivity(
        Intent(ACTION_PUSH_APP)
            .setPackage(EXT_SETTINGS_PACKAGE)
            .putExtra(Intent.EXTRA_PACKAGE_NAME, app.packageName)
            .putExtra(Intent.EXTRA_USER_ID, app.userId)
    )
}
