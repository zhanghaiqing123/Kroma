package dev.kroma.open

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import java.io.File
import java.util.Locale
import org.json.JSONObject

/**
 * 相册自动分类：CLIP 零样本识别「写实 / 动漫 / 3D」，NSFW 用 App 自带的检测器。
 * 识别结果先写进 meta（category），再由用户一键移入分类文件夹。
 */
object AlbumClassify {
    const val NONE = ""
    const val PHOTO = "photo"      // 写实
    const val ANIME = "anime"      // 动漫
    const val THREE_D = "3d"       // 3D
    const val NSFW = "nsfw"

    fun label(cat: String): String = when (cat) {
        PHOTO -> "写实"
        ANIME -> "动漫"
        THREE_D -> "3D"
        NSFW -> "NSFW"
        else -> "未分类"
    }

    /** 分类文件夹在历史目录下面：history/写实、history/动漫、history/3D、history/NSFW */
    fun folders(historyDir: File): Map<String, File> = mapOf(
        PHOTO to File(historyDir, "写实"), ANIME to File(historyDir, "动漫"), THREE_D to File(historyDir, "3D"), NSFW to File(historyDir, "NSFW")
    )

    /** 把一条历史的分类写进 meta */
    fun setCategory(f: File, cat: String) {
        runCatching {
            val j = History.meta(f).put("category", cat)
            File(f.parentFile, f.nameWithoutExtension + ".json").writeText(j.toString())
            History.invalidate()
        }
    }

    fun category(f: File) = History.meta(f).optString("category", NONE)

    /** 移到分类文件夹：history/写实/xxx.png */
    fun moveTo(f: File, cat: String, historyDir: File): Boolean {
        if (cat == NONE) return false
        val dir = folders(historyDir)[cat] ?: return false
        dir.mkdirs()
        val dst = File(dir, f.name)
        val moved = runCatching { f.renameTo(dst) }.getOrDefault(false) || runCatching {
            f.copyTo(dst, overwrite = true); f.delete(); true
        }.getOrDefault(false)
        if (moved) {
            val jf = File(dir, f.nameWithoutExtension + ".json")
            runCatching { File(f.parentFile, f.nameWithoutExtension + ".json").renameTo(jf) }
            setCategory(dst, cat)
            History.invalidate()
        }
        return moved
    }
}
