package com.htmlwallpaper

import android.content.Context
import android.content.SharedPreferences

/** Cài đặt dùng chung giữa MainActivity và HtmlWallpaperService (cùng một process). */
object Prefs {
    private const val NAME = "settings"

    const val KEY_ACTIVE = "active_id"          // id wallpaper đang dùng trong thư viện
    const val KEY_VERSION = "version"           // đổi giá trị này để service nạp lại trang
    const val KEY_MUTED = "muted"
    const val KEY_VOLUME = "volume"             // 0..300 (%), nhân với âm lượng gốc của trang
    const val KEY_SCALE = "scale"               // 50 | 75 | 100 (% độ phân giải render)
    const val KEY_FPS = "fps"                   // 0 = không giới hạn | 30 | 60
    const val KEY_LOW_BATTERY = "low_battery"   // pin yếu thì tự hạ xuống 30 FPS
    const val KEY_GYRO = "gyro"
    const val KEY_WAKE = "wake_mode"            // 0 = giữ nguyên | 1 = chạy lại cảnh đang hiện | 2 = về cảnh A
    const val KEY_WAKE_AUDIO = "wake_audio"     // phát lại nhạc từ đầu cùng cảnh

    fun of(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
