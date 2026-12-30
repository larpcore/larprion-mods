package com.orion.emu.mods.tr

import android.content.Context
import com.orion.emu.library.Download
import com.orion.emu.library.Downloader
import org.json.JSONObject
import java.io.File

data class CatalogTool(
    val id: String,
    val title: String,
    val gameTitle: String,
    val version: String,
    val description: String,
    val author: String?,
    val assetUrls: List<String>,
    val assetSize: Long,
    val assetSha256: String,
    val format: String,
    val installType: String,
    val entry: String?,
)

object ModCatalog {
    const val URL = "https://raw.githubusercontent.com/larpcore/larprion-mods/main/catalog.json"

    fun download(context: Context, tool: CatalogTool, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        require(tool.assetUrls.isNotEmpty()) { "No download URL for ${tool.title}" }
        val name = tool.assetUrls.first().substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "${tool.id}-${tool.version}.${tool.format}" }
        val target = File(context.cacheDir, "trmods/downloads/$name")
        Downloader().fetch(
            Download(tool.assetUrls, target, tool.assetSize, tool.assetSha256.ifBlank { null }),
            progress,
        )
        return target
    }

    fun fetch(context: Context): List<CatalogTool> {
        val target = File(context.cacheDir, "trmods/catalog.json")
        Downloader().fetch(Download(listOf(URL), target))
        val root = JSONObject(target.readText(Charsets.UTF_8))
        val array = root.optJSONArray("tools") ?: return emptyList()
        val out = ArrayList<CatalogTool>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val asset = o.optJSONObject("asset") ?: continue
            val urls = asset.optJSONArray("urls") ?: continue
            val urlList = ArrayList<String>()
            for (j in 0 until urls.length()) urlList.add(urls.getString(j))
            val install = o.optJSONObject("install")
            val game = o.optJSONObject("game")
            out.add(
                CatalogTool(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    gameTitle = game?.optString("title") ?: "",
                    version = o.optString("version"),
                    description = o.optString("description"),
                    author = o.optString("author").takeIf { it.isNotBlank() },
                    assetUrls = urlList,
                    assetSize = asset.optLong("size"),
                    assetSha256 = asset.optString("sha256"),
                    format = asset.optString("format", "zip"),
                    installType = install?.optString("type") ?: "archive",
                    entry = install?.optString("entry")?.takeIf { it.isNotBlank() },
                )
            )
        }
        return out
    }
}
