package dev.kroma.open

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession

/**
 * CLIP 零样本图像分类：图像编码器（CLIP Vi-B/16，量化 ONNX）+ 预计算的文本向量。
 * 文本向量在构建时算好放进 assets，所以手机上只跑图像编码器。
 */
object ClipClassifier {
    const val MODEL = "clip-vision.onnx"
    private const val SIZE = 224
    private var sess: OrtSession? = null
    private var sessPath = ""
    private var texts: Array<FloatArray>? = null

    /** assets 里预计算的文本向量：每行 512 个 float */
    fun loadTexts(ctx: android.content.Context): Array<FloatArray>? {
        texts?.let { return it }
        return runCatching {
            val a = ctx.assets.open("clip_texts.bin").use { it.readBytes() }
            val bb = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN)
            val n = bb.int
            require(n in 1..32)
            Array(n) {
                val v = FloatArray(512)
                for (i in 0 until 512) v[i] = bb.float
                v
            }.also { texts = it }
        }.getOrNull()
    }

    fun modelFile(root: File) = File(root, "onnx/$MODEL")

    /** 图像向量（已归一化） */
    fun embed(ctx: android.content.Context, root: File, bmp: Bitmap, fit: Boolean = false): FloatArray? {
        val f = modelFile(root)
        if (!f.isFile) return null
        val env = OrtEnvironment.getEnvironment()
        val s = synchronized(this) {
            sess?.takeIf { sessPath == f.absolutePath } ?: env.createSession(f.absolutePath, OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) })
                .also { sess?.close(); sess = it; sessPath = f.absolutePath }
        }
        // CLIP 的预处理：默认「放大后中心裁剪」；fit=true 用「整图缩放不裁」（严格模式的第二视角）
        val w = bmp.width; val h = bmp.height
        val scale = if (fit) SIZE.toFloat() / minOf(w, h) else maxOf(SIZE.toFloat() / w, SIZE.toFloat() / h)
        val sw = maxOf(SIZE, (w * scale).toInt()); val sh = maxOf(SIZE, (h * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val x = (sw - SIZE) / 2; val y = (sh - SIZE) / 2
        val crop = Bitmap.createBitmap(scaled, x, y, SIZE, SIZE)
        val px = IntArray(SIZE * SIZE); crop.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        // CLIP 的归一化：每个通道自己的均值/标准差
        val mean = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        val std = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)
        val inp = FloatArray(3 * SIZE * SIZE)
        for (c in 0 until 3) for (p in 0 until SIZE * SIZE) {
            val v = px[p]
            val raw = when (c) { 0 -> (v shr 16) and 0xFF; 1 -> (v shr 8) and 0xFF; else -> v and 0xFF }
            inp[c * SIZE * SIZE + p] = (raw / 255f - mean[c]) / std[c]
        }
        val out = OnnxTensor.createTensor(env, FloatBuffer.wrap(inp), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                val b = (r[0] as OnnxTensor).floatBuffer
                val arr = FloatArray(b.remaining()); b.get(arr); arr
            }
        }
        // vision_model_quantized 输出的是 image_embeds（已投影到 512）
        val v = FloatArray(512)
        if (out.size < 512) return null
        for (i in 0 until 512) v[i] = out[i]
        var n = 0f
        for (x1 in v) n += x1 * x1
        n = if (n > 0) 1f / kotlin.math.sqrt(n) else 0f
        for (i in v.indices) v[i] *= n
        return v
    }

    /** 单视角分类：类别索引 + 与文本向量的余弦分数 */
    private fun classifyOne(ts: Array<FloatArray>, iv: FloatArray): Pair<Int, Float> {
        var best = 0; var bestScore = -2f
        for (i in ts.indices) {
            var dot = 0f
            for (k in 0 until 512) dot += iv[k] * ts[i][k]
            if (dot > bestScore) { bestScore = dot; best = i }
        }
        return best to bestScore
    }

    /**
     * 分类结果：类别 + 置信分（top1 − top2 的余弦差距）。
     * strict=true：中心裁剪与整图缩放两个视角各判一次，一致且差距达 MARGIN 才返回；否则 null = 未分类。
     * strict=false：单视角；差距 < MARGIN 返回 null = 未分类。
     */
    fun classify(ctx: android.content.Context, root: File, bmp: Bitmap, strict: Boolean = false): Pair<String, Float?>? {
        val ts = loadTexts(ctx) ?: return null
        val iv1 = embed(ctx, root, bmp, fit = false) ?: return null
        val (best, bestScore) = classifyOne(ts, iv1)
        var second = -2f
        for (i in ts.indices) {
            if (i == best) continue
            var dot = 0f
            for (k in 0 until 512) dot += iv1[k] * ts[i][k]
            if (dot > second) second = dot
        }
        val margin = bestScore - second
        if (margin < MARGIN) return null
        if (strict) {
            val iv2 = embed(ctx, root, bmp, fit = true) ?: return null
            val (best2, _) = classifyOne(ts, iv2)
            if (best2 != best) return null
        }
        return CATS[best] to margin
    }

    /** top1 − top2 低于这个差距视为"瞎猜"，归未分类（按实测校准：正确分类的差距多在 0.01–0.03） */
    const val MARGIN = 0.005f

    /** 与 assets 里的文本向量顺序一致 */
    val CATS = arrayOf(AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D)
}
