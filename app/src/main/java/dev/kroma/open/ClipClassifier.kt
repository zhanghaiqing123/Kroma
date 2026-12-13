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
    fun embed(ctx: android.content.Context, root: File, bmp: Bitmap): FloatArray? {
        val f = modelFile(root)
        if (!f.isFile) return null
        val env = OrtEnvironment.getEnvironment()
        val s = synchronized(this) {
            sess?.takeIf { sessPath == f.absolutePath } ?: env.createSession(f.absolutePath, OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) })
                .also { sess?.close(); sess = it; sessPath = f.absolutePath }
        }
        // CLIP 的预处理：resize 到 224，短边居中裁剪，再归一化
        val w = bmp.width; val h = bmp.height
        val scale = maxOf(SIZE.toFloat() / w, SIZE.toFloat() / h)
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

    /** 分类结果：类别 + 分数 */
    fun classify(ctx: android.content.Context, root: File, bmp: Bitmap): Pair<String, Float>? {
        val ts = loadTexts(ctx) ?: return null
        val iv = embed(ctx, root, bmp) ?: return null
        var best = 0; var bestScore = -2f
        for (i in ts.indices) {
            var dot = 0f
            for (k in 0 until 512) dot += iv[k] * ts[i][k]
            if (dot > bestScore) { bestScore = dot; best = i }
        }
        return CATS[best] to bestScore
    }

    /** 与 assets 里的文本向量顺序一致 */
    val CATS = arrayOf(AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D)
}
