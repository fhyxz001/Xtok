package com.tw.downloader

import android.content.Context
import androidx.compose.runtime.*
import com.tw.downloader.ui.theme.AppTheme

internal enum class PreviewPolicy(val label: String) { WIFI("仅 Wi-Fi 和本地"), ALL("所有网络"), OFF("关闭") }

internal class PersonalSettings(context: Context) {
    private val prefs = context.getSharedPreferences("personal", Context.MODE_PRIVATE)
    var theme by mutableStateOf(AppTheme.entries.find { it.name == prefs.getString("theme", null) }?.current ?: AppTheme.NIGHT)
        private set
    var previews by mutableStateOf(PreviewPolicy.entries.find { it.name == prefs.getString("previews", null) } ?: PreviewPolicy.WIFI)
        private set
    var locked by mutableStateOf(prefs.getBoolean("lock", false))
        private set
    var secure by mutableStateOf(prefs.getBoolean("secure", false))
        private set

    fun choose(value: AppTheme) { theme = value.current; prefs.edit().putString("theme", theme.name).apply() }
    fun preview(value: PreviewPolicy) { previews = value; prefs.edit().putString("previews", value.name).apply() }
    fun protect(value: Boolean) { locked = value; prefs.edit().putBoolean("lock", value).apply() }
    fun preventCapture(value: Boolean) { secure = value; prefs.edit().putBoolean("secure", value).apply() }
}
