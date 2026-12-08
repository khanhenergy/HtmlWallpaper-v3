package com.htmlwallpaper

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class HtmlItem(
    val id: String,
    val name: String,
    val size: Long,
    val added: Long,
    val lastUsed: Long,
    val favorite: Boolean
)

/**
 * Thư viện các file HTML đã thêm. Mỗi file nằm ở filesDir/library/<id>/index.html,
 * danh sách (tên, yêu thích, lần dùng gần nhất...) nằm trong filesDir/library/index.json.
 */
object Library {
    private const val INDEX = "index.json"

    fun root(ctx: Context): File = File(ctx.filesDir, "library").apply { mkdirs() }
    fun itemDir(ctx: Context, id: String): File = File(root(ctx), id)
    fun htmlFile(ctx: Context, id: String): File = File(itemDir(ctx, id), "index.html")
    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    /** Yêu thích lên đầu, rồi đến cái dùng gần đây, rồi cái mới thêm. */
    fun sorted(items: List<HtmlItem>): List<HtmlItem> =
        items.sortedWith(
            compareByDescending<HtmlItem> { it.favorite }
                .thenByDescending { it.lastUsed }
                .thenByDescending { it.added }
        )

    @Synchronized
    fun load(ctx: Context): List<HtmlItem> {
        val f = File(root(ctx), INDEX)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HtmlItem(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    size = o.optLong("size"),
                    added = o.optLong("added"),
                    lastUsed = o.optLong("lastUsed"),
                    favorite = o.optBoolean("fav")
                )
            }.filter { htmlFile(ctx, it.id).exists() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun save(ctx: Context, items: List<HtmlItem>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("size", it.size)
                    .put("added", it.added)
                    .put("lastUsed", it.lastUsed)
                    .put("fav", it.favorite)
            )
        }
        val tmp = File(root(ctx), "$INDEX.tmp")
        tmp.writeText(arr.toString())
        val dst = File(root(ctx), INDEX)
        if (dst.exists()) dst.delete()
        tmp.renameTo(dst)
    }

    @Synchronized
    fun add(ctx: Context, item: HtmlItem) = save(ctx, load(ctx) + item)

    @Synchronized
    fun update(ctx: Context, id: String, change: (HtmlItem) -> HtmlItem) =
        save(ctx, load(ctx).map { if (it.id == id) change(it) else it })

    @Synchronized
    fun remove(ctx: Context, id: String) {
        itemDir(ctx, id).deleteRecursively()
        save(ctx, load(ctx).filter { it.id != id })
    }
}
