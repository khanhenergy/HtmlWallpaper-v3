package com.htmlwallpaper

import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import java.io.IOException
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { Prefs.of(this) }
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var tvActive: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvVol: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnAdd: MaterialButton
    private lateinit var btnApply: MaterialButton
    private lateinit var slVol: Slider
    private lateinit var list: android.widget.LinearLayout

    private val picker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importAll(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvActive = findViewById(R.id.tvActive)
        tvStatus = findViewById(R.id.tvStatus)
        tvVol = findViewById(R.id.tvVol)
        tvEmpty = findViewById(R.id.tvEmpty)
        progress = findViewById(R.id.progress)
        btnAdd = findViewById(R.id.btnAdd)
        btnApply = findViewById(R.id.btnApply)
        slVol = findViewById(R.id.slVol)
        list = findViewById(R.id.list)
        val swSound = findViewById<MaterialSwitch>(R.id.swSound)
        val swGyro = findViewById<MaterialSwitch>(R.id.swGyro)
        val swLowBattery = findViewById<MaterialSwitch>(R.id.swLowBattery)
        val rgScale = findViewById<RadioGroup>(R.id.rgScale)
        val rgFps = findViewById<RadioGroup>(R.id.rgFps)

        btnAdd.setOnClickListener { picker.launch(arrayOf("*/*")) }
        btnApply.setOnClickListener { openWallpaperPreview() }

        // Âm thanh
        swSound.isChecked = !prefs.getBoolean(Prefs.KEY_MUTED, false)
        slVol.isEnabled = swSound.isChecked
        swSound.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(Prefs.KEY_MUTED, !on).apply()
            slVol.isEnabled = on
        }
        val vol = prefs.getInt(Prefs.KEY_VOLUME, 100).coerceIn(0, 300)
        slVol.value = (vol / 10 * 10).toFloat()
        tvVol.text = "Âm lượng: $vol%"
        slVol.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            tvVol.text = "Âm lượng: ${value.toInt()}%"
            if (fromUser) prefs.edit().putInt(Prefs.KEY_VOLUME, value.toInt()).apply()
        })

        // Chất lượng hình
        rgScale.check(
            when (prefs.getInt(Prefs.KEY_SCALE, 100)) {
                50 -> R.id.rb50
                75 -> R.id.rb75
                else -> R.id.rb100
            }
        )
        rgScale.setOnCheckedChangeListener { _, id ->
            val scale = when (id) {
                R.id.rb50 -> 50
                R.id.rb75 -> 75
                else -> 100
            }
            prefs.edit().putInt(Prefs.KEY_SCALE, scale).apply()
        }

        // FPS
        rgFps.check(
            when (prefs.getInt(Prefs.KEY_FPS, 60)) {
                30 -> R.id.fps30
                0 -> R.id.fpsMax
                else -> R.id.fps60
            }
        )
        rgFps.setOnCheckedChangeListener { _, id ->
            val fps = when (id) {
                R.id.fps30 -> 30
                R.id.fpsMax -> 0
                else -> 60
            }
            prefs.edit().putInt(Prefs.KEY_FPS, fps).apply()
        }
        swLowBattery.isChecked = prefs.getBoolean(Prefs.KEY_LOW_BATTERY, true)
        swLowBattery.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(Prefs.KEY_LOW_BATTERY, on).apply()
        }

        // Khi bật lại màn hình
        val rgWake = findViewById<RadioGroup>(R.id.rgWake)
        val swWakeAudio = findViewById<MaterialSwitch>(R.id.swWakeAudio)
        val wake = prefs.getInt(Prefs.KEY_WAKE, 1)
        rgWake.check(
            when (wake) {
                0 -> R.id.wakeKeep
                2 -> R.id.wakeA
                else -> R.id.wakeRestart
            }
        )
        swWakeAudio.isChecked = prefs.getBoolean(Prefs.KEY_WAKE_AUDIO, true)
        swWakeAudio.isEnabled = wake != 0
        rgWake.setOnCheckedChangeListener { _, id ->
            val mode = when (id) {
                R.id.wakeKeep -> 0
                R.id.wakeA -> 2
                else -> 1
            }
            prefs.edit().putInt(Prefs.KEY_WAKE, mode).apply()
            swWakeAudio.isEnabled = mode != 0
        }
        swWakeAudio.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(Prefs.KEY_WAKE_AUDIO, on).apply()
        }

        // Gyro
        swGyro.isChecked = prefs.getBoolean(Prefs.KEY_GYRO, true)
        swGyro.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(Prefs.KEY_GYRO, on).apply()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ giao diện

    private fun refresh() {
        val items = Library.sorted(Library.load(this))
        val activeId = prefs.getString(Prefs.KEY_ACTIVE, null)
        val active = items.firstOrNull { it.id == activeId }

        tvActive.text = if (active != null) "Đang chọn: ${active.name}" else "Chưa chọn wallpaper nào"
        btnApply.isEnabled = active != null
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val info = WallpaperManager.getInstance(this).wallpaperInfo
        val isOurWallpaper = info != null &&
            info.packageName == packageName &&
            info.serviceName == HtmlWallpaperService::class.java.name
        tvStatus.text =
            if (isOurWallpaper) "App này đang là hình nền động của màn hình chính."
            else "App này chưa được đặt làm hình nền."

        list.removeAllViews()
        for (item in items) {
            val row = layoutInflater.inflate(R.layout.item_html, list, false)
            row.findViewById<TextView>(R.id.tvName).text = item.name
            val used = when {
                item.id == activeId -> "đang chọn"
                item.lastUsed > 0 -> "dùng " + DateUtils.getRelativeTimeSpanString(item.lastUsed)
                else -> "mới thêm"
            }
            row.findViewById<TextView>(R.id.tvMeta).text =
                "${Formatter.formatShortFileSize(this, item.size)} · $used"

            val btnFav = row.findViewById<MaterialButton>(R.id.btnFav)
            btnFav.text = if (item.favorite) "★" else "☆"
            btnFav.setOnClickListener {
                Library.update(this, item.id) { it.copy(favorite = !it.favorite) }
                refresh()
            }
            row.findViewById<MaterialButton>(R.id.btnDel).setOnClickListener { confirmDelete(item) }
            row.setOnClickListener {
                activate(item.id)
                if (!isOurWallpaper) toast("Đã chọn. Bấm “Đặt làm hình nền” để áp dụng.")
            }
            list.addView(row)
        }
    }

    private fun setBusy(busy: Boolean) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        btnAdd.isEnabled = !busy
    }

    private fun activate(id: String) {
        Library.update(this, id) { it.copy(lastUsed = System.currentTimeMillis()) }
        prefs.edit()
            .putString(Prefs.KEY_ACTIVE, id)
            .putLong(Prefs.KEY_VERSION, System.currentTimeMillis())
            .apply()
        refresh()
    }

    private fun confirmDelete(item: HtmlItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Xoá khỏi thư viện?")
            .setMessage(item.name)
            .setNegativeButton("Huỷ", null)
            .setPositiveButton("Xoá") { _, _ ->
                Library.remove(this, item.id)
                if (prefs.getString(Prefs.KEY_ACTIVE, null) == item.id) {
                    prefs.edit()
                        .remove(Prefs.KEY_ACTIVE)
                        .putLong(Prefs.KEY_VERSION, System.currentTimeMillis())
                        .apply()
                }
                refresh()
            }
            .show()
    }

    // ------------------------------------------------------------------ thêm file

    /** Chép các file được chọn vào bộ nhớ trong của app (file có thể rất nặng nên làm ở luồng nền). */
    private fun importAll(uris: List<Uri>) {
        setBusy(true)
        io.execute {
            var added = 0
            var firstId: String? = null
            val errors = mutableListOf<String>()

            for (uri in uris) {
                val name = queryName(uri) ?: "wallpaper.html"
                val id = Library.newId()
                try {
                    val dir = Library.itemDir(this, id)
                    dir.mkdirs()
                    val dest = Library.htmlFile(this, id)
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IOException("không mở được file")
                    input.use { src -> dest.outputStream().use { dst -> src.copyTo(dst, 1 shl 16) } }

                    // Kiểm tra sơ bộ: 2KB đầu phải có dấu '<' (giống HTML)
                    val head = ByteArray(2048)
                    val n = dest.inputStream().use { it.read(head) }
                    if (n <= 0 || String(head, 0, n, Charsets.UTF_8).indexOf('<') < 0) {
                        throw IOException("không giống file HTML")
                    }

                    Library.add(this, HtmlItem(id, name, dest.length(), System.currentTimeMillis(), 0L, false))
                    if (firstId == null) firstId = id
                    added++
                } catch (e: Exception) {
                    Library.itemDir(this, id).deleteRecursively()
                    errors += "$name: ${e.message}"
                }
            }

            runOnUiThread {
                setBusy(false)
                // Lần đầu thêm file thì tự chọn luôn file đầu tiên
                val first = firstId
                if (first != null && prefs.getString(Prefs.KEY_ACTIVE, null) == null) activate(first) else refresh()
                val msg = buildString {
                    if (added > 0) append("Đã thêm $added file.")
                    if (errors.isNotEmpty()) append(" Lỗi: ${errors.joinToString("; ")}")
                }
                toast(msg.trim())
            }
        }
    }

    private fun queryName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** Mở màn hình xem trước của hệ thống, ở đó bấm "Đặt hình nền" là xong. */
    private fun openWallpaperPreview() {
        val component = ComponentName(this, HtmlWallpaperService::class.java)
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            } catch (e2: ActivityNotFoundException) {
                toast("Máy không hỗ trợ hình nền động")
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
