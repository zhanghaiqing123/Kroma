package dev.kroma.open

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * 翻译引擎（三个来源配置互相独立）：
 *  - PLaMo 3 0.8B：随模型包自带，无可调项
 *  - Hy-MT3 1.8B：有系统提示词、temperature、max tokens；模型可下载/删除
 *  - 云端 LLM：base URL / key / model / 多套提示词模板 / temperature / max tokens / 额外 JSON
 * 只在用户点「翻译」时调用；每次一次性进程，结束即卸载。
 */
object TrEngine {
    const val PLaMO = "plamo"
    const val HYMT3 = "hymt3"
    const val CLOUD = "cloud"

    /** 提示词模板：简单 = system + user（$1 是原文）；高级 = JSON messages 数组（每段 $1 也替换） */
    data class CloudTemplate(val name: String, val mode: String, val system: String, val user: String, val adv: String) {
        val isAdvanced get() = mode == "advanced"
    }

    private fun p(ctx: Context) = ctx.getSharedPreferences("kroma", Context.MODE_PRIVATE)

    fun engine(ctx: Context): String = p(ctx).getString("tr_engine", PLaMO) ?: PLaMO

    // ── Hy-MT3 ──
    // 纯翻译（默认）：强约束，不让模型续写
    const val HYMT3_DEFAULT_SYSTEM = "You are a translation engine. Translate the Chinese text into English. " +
        "Output only the English translation. Do not explain, do not expand, do not add details."
    // Danbooru 标签化的系统提示词（可选模板）
    const val HYMT3_TAG_SYSTEM = "Translate the following text into English for an AI image generator. " +
        "Comma-separated short items are Danbooru-style tags: keep them short English tags. " +
        "Longer phrases are scene descriptions: translate them as natural English. Keep the commas and the order, output only the translation."

    /** Hy-MT3 的提示词模板：system + user（$1 是输入框内容），和云端一样简单直白 */
    data class HmTemplate(val name: String, val system: String, val user: String)

    fun hmTemplates(ctx: Context): List<HmTemplate> {
        val raw = p(ctx).getString("tr_hymt3_templates", "")
        if (!raw.isNullOrBlank()) {
            runCatching {
                val a = JSONArray(raw); val out = ArrayList<HmTemplate>()
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    out.add(HmTemplate(o.optString("name", "?"), o.optString("system", ""), o.optString("user", "$1")))
                }
                if (out.isNotEmpty()) return out
            }
        }
        return listOf(
            HmTemplate("纯翻译", HYMT3_DEFAULT_SYSTEM, "$1"),
            HmTemplate("Danbooru 标签", HYMT3_TAG_SYSTEM, "$1"),
            HmTemplate("官方指令", "", "Translate the following segment into English, without additional explanation.\n\n$1")
        )
    }
    fun hmTemplateIndex(ctx: Context): Int = p(ctx).getInt("tr_hymt3_template", 0)
    fun hmTemplate(ctx: Context): HmTemplate {
        val t = hmTemplates(ctx)
        return t.getOrNull(hmTemplateIndex(ctx).coerceIn(0, t.size - 1)) ?: t.first()
    }
    fun saveHmTemplates(ctx: Context, list: List<HmTemplate>, select: Int) {
        val a = JSONArray()
        for (t in list) a.put(JSONObject().put("name", t.name).put("system", t.system).put("user", t.user))
        p(ctx).edit().putString("tr_hymt3_templates", a.toString()).putInt("tr_hymt3_template", select.coerceIn(0, list.size - 1)).apply()
    }

    fun hymt3System(ctx: Context): String = hmTemplate(ctx).system.ifBlank { HYMT3_DEFAULT_SYSTEM }
    fun hymt3Temp(ctx: Context): Float = p(ctx).getFloat("tr_hymt3_temp", 0f)
    fun hymt3Max(ctx: Context): Int = p(ctx).getInt("tr_hymt3_max", 512)

    // ── 云端 ──
    fun cloudUrl(ctx: Context): String = p(ctx).getString("tr_cloud_url", "https://api.openai.com/v1")?.trimEnd('/') ?: "https://api.openai.com/v1"
    fun cloudKey(ctx: Context): String = p(ctx).getString("tr_cloud_key", "") ?: ""
    fun cloudModel(ctx: Context): String = p(ctx).getString("tr_cloud_model", "gpt-4o-mini") ?: "gpt-4o-mini"
    fun cloudTemp(ctx: Context): Float = p(ctx).getFloat("tr_cloud_temp", 0.2f)
    fun cloudMax(ctx: Context): Int = p(ctx).getInt("tr_cloud_max", 512)
    fun cloudExtra(ctx: Context): String = p(ctx).getString("tr_cloud_extra", "") ?: ""

    fun templates(ctx: Context): List<CloudTemplate> {
        val raw = p(ctx).getString("tr_cloud_templates", "")
        if (!raw.isNullOrBlank()) {
            runCatching {
                val a = JSONArray(raw); val out = ArrayList<CloudTemplate>()
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    out.add(CloudTemplate(
                        o.optString("name", "?"),
                        o.optString("mode", if (o.has("adv")) "advanced" else "simple"),
                        o.optString("system", ""),
                        o.optString("user", "$1"),
                        o.optString("adv", "")))
                }
                if (out.isNotEmpty()) return out
            }
        }
        return listOf(
            CloudTemplate("Danbooru tags", "simple", HYMT3_DEFAULT_SYSTEM, "$1", ""),
            CloudTemplate("自然语言", "simple",
                "Translate the following Chinese text into natural English suitable as an AI image prompt. Output only the translation, no explanation.",
                "$1", "")
        )
    }
    fun templateIndex(ctx: Context): Int = p(ctx).getInt("tr_cloud_template", 0)
    fun cloudTemplate(ctx: Context): CloudTemplate {
        val t = templates(ctx)
        return t.getOrNull(templateIndex(ctx).coerceIn(0, t.size - 1)) ?: t.first()
    }

    /** 按模板拼云端 messages：简单 = system（可空）+ user；高级 = 模板 JSON 数组，每段 content 里 $1 换成原文 */
    fun cloudMessages(ctx: Context, src: String): JSONArray {
        val t = cloudTemplate(ctx)
        val out = JSONArray()
        if (t.isAdvanced) {
            val arr = runCatching { JSONArray(t.adv) }.getOrNull() ?: JSONArray().put(JSONObject().put("role", "user").put("content", "$1"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.put(JSONObject().put("role", o.optString("role", "user")).put("content", o.optString("content", "").replace("$1", src)))
            }
            if (out.length() == 0) out.put(JSONObject().put("role", "user").put("content", src))
        } else {
            if (t.system.isNotBlank()) out.put(JSONObject().put("role", "system").put("content", t.system))
            out.put(JSONObject().put("role", "user").put("content", t.user.replace("$1", src)))
        }
        return out
    }

    // ───────────────────────── 调用 ─────────────────────────

    fun translate(ctx: Context, root: File, src: String, log: (String) -> Unit): String? = when (engine(ctx)) {
        HYMT3 -> hmt(ctx, root, src, log)
        CLOUD -> cloud(ctx, src, log)
        else -> Translator.translate(ctx, root, src, log)
    }

    /** 翻译完/生成前：把可能残留的翻译进程杀掉，别和生图抢 CPU */
    fun stopAll(log: (String) -> Unit) {
        runCatching {
            val p = ProcessBuilder("/system/bin/sh", "-c", "pidof libllamacomp.so").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            p.waitFor(3, TimeUnit.SECONDS)
            if (out.isNotEmpty()) {
                ProcessBuilder("/system/bin/sh", "-c", "kill -9 $out").start().waitFor(3, TimeUnit.SECONDS)
                log("translation: stopped leftover llamacomp ($out)")
            }
        }
    }

    private fun hmt(ctx: Context, root: File, src: String, log: (String) -> Unit): String? {
        val model = TrModels.file(root)
        if (!model.isFile) { log("translation: no Hy-MT3 model (hymt3/${TrModels.NAME})"); return null }
        val exe = File(ctx.applicationInfo.nativeLibraryDir, "libllamacomp.so")
        if (!exe.isFile) { log("translation: libllamacomp.so missing"); return null }
        val tmpl = hmTemplate(ctx)
        val sys = tmpl.system.ifBlank { HYMT3_DEFAULT_SYSTEM }
        val user = tmpl.user.ifBlank { "$1" }.replace("$1", src)
        val t0 = System.currentTimeMillis()
        val inp = File(ctx.cacheDir, "hmt_in.txt").apply {
            writeText("<|startoftext|><|user|>" + sys + "\n\n" + user + "<|assistant|>")
        }
        val cmd = listOf(exe.absolutePath, "-m", model.absolutePath, "-f", inp.absolutePath, "-n", hymt3Max(ctx).toString(),
            "--temp", hymt3Temp(ctx).toString(), "-t", "4", "-c", "2048", "-no-cnv", "--no-display-prompt", "-r", "<|endoftext|>")
        return runCatching {
            val proc = ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
            val out = proc.inputStream.bufferedReader().readText()
            if (!proc.waitFor(120, TimeUnit.SECONDS)) { proc.destroyForcibly(); null }
            else cleanHmt(out).takeIf { it.isNotEmpty() }
        }.getOrNull().also { log("translation ${langOf(src)} -> en (Hy-MT3) ${System.currentTimeMillis() - t0} ms: ${it ?: "failed"}") }
    }

    private fun cloud(ctx: Context, src: String, log: (String) -> Unit): String? {
        val key = cloudKey(ctx)
        if (key.isEmpty()) { log("translation: no cloud API key"); return null }
        val t0 = System.currentTimeMillis()
        return runCatching {
            val body = JSONObject()
                .put("model", cloudModel(ctx))
                .put("temperature", cloudTemp(ctx))
                .put("max_tokens", cloudMax(ctx))
                .put("messages", cloudMessages(ctx, src))
            cloudExtra(ctx).trim().takeIf { it.startsWith("{") }?.let { extra ->
                runCatching { val o = JSONObject(extra); for (k in o.keys()) if (!body.has(k)) body.put(k, o.get(k)) }
            }
            val c = (URL("${cloudUrl(ctx)}/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 15000; readTimeout = 45000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $key")
                doOutput = true
            }
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) { log("translation: cloud HTTP $code: ${txt.take(200)}"); null }
            else JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }.also { log("translation (cloud ${cloudModel(ctx)}) ${System.currentTimeMillis() - t0} ms: ${it ?: "failed"}") }
    }

    /** 混元的输出常带各种特殊 token 文本（<|endoftext|>、</td>、</startoftext>…）：截断 + 去掉所有 <...> 标签 */
    private fun cleanHmt(out: String): String {
        var t = out
        for (stop in listOf("[end of text]", "<|endoftext|>", "<|assistant|>", "<|user|>", "<|startoftext|>", "</startoftext>", "</step>"))
            t = t.substringBefore(stop)
        t = t.replace("<br>", "\n").replace("<br/>", "\n")
        t = t.replace(Regex("<[^<>]{1,80}>"), "")   // </td>、</step>、<|...|> 之类
        return t.trim()
    }

    fun langOf(s: String): String {
        var ko = 0; var kana = 0; var han = 0; var ru = 0
        for (c in s) when (c) {
            in '가'..'힯' -> ko++
            in '぀'..'ヿ' -> kana++
            in '㐀'..'鿿' -> han++
            in 'Ѐ'..'ӿ' -> ru++
        }
        return when { ko > 0 -> "ko"; kana > 0 -> "ja"; han > 0 -> "zh"; ru > 0 -> "ru"; else -> "en" }
    }
}
