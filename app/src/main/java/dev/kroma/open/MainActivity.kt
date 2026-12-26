package dev.kroma.open

import kotlin.math.roundToInt
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import kotlin.concurrent.thread

/** the fewest steps the slider offers */
private const val MIN_STEPS = 1

/**
 * One screen at a time, built in code: the first-run agreement, the model download for this phone's chip,
 * then generation, for whichever model is picked (Krea 2, Anima, MOSS-Image, FLUX.2 Klein, SDXL, or YuE2 for songs): prompt,
 * steps, seed, aspect ratio, repeat count, LoRAs, and a start picture where the model takes one.
 */
/** the node graph screen reachable (see [MainActivity.nodeScreen]) */
internal const val NODE_GRAPH = false
/** Krea 2 editing: kept in the code, off (its edits changed the composition and bled colour) */
internal const val KREA_EDIT = false

open class MainActivity : Activity() {
    lateinit var models: Models
    val prefs by lazy { getSharedPreferences("kroma", MODE_PRIVATE) }
    /** debug builds only: the screens on a phone that cannot run the models (to look at the layout and the wording), as an 8 Gen 2 */
    internal val uiPreview by lazy { BuildConfig.DEBUG && Chip.detect() == null && prefs.getBoolean("ui_preview", false) }
    val chip by lazy { Chip.detect() ?: Chip.GEN2.takeIf { uiPreview } }
    @Volatile internal var running = false
    @Volatile internal var trSource: String? = null; @Volatile internal var trText: String? = null   // this run's prompt as written and as PLaMo translated it (Translator)
    @Volatile internal var stopRequested = false
    @Volatile internal var scout: Scout? = null          // a run that only looks at a few seeds' compositions
    internal val runFiles = java.util.Collections.synchronizedList(ArrayList<File>())   // the pictures of the run going on (the automatic x2)
    /** the step count kept for a model, and for each fine-tune of it on its own */
    /** the step the picture being made is at (0 on), -1 before its first; and its steps: the stop button's choice */
    @Volatile internal var stepNow = -1
    // the local picture API (LocalApi): the request being drawn, and the screen's side of starting one (set in main())
    @Volatile internal var apiTask: LocalApi.Task? = null
    internal var apiGo: ((LocalApi.Req) -> String?)? = null
    @Volatile internal var apiModel: (() -> String)? = null
    @Volatile internal var apiProps: (() -> org.json.JSONObject)? = null
    @Volatile internal var runLoras: List<Pair<String, Int>>? = null   // the LoRAs of the picture being made (a request's may not be the screen's)
    @Volatile internal var stepsNow = 0
    internal var runPromptRaw: String? = null       // the prompt as typed before keyword expansion (metadata prompt_raw)
    internal var onChatImagePicked: ((android.net.Uri) -> Unit)? = null   // 对话页附件：相册选图回调（页开着才有）
    internal var promptRecount: (() -> Unit)? = null // 模板/开关变化后让主页重新统计提示词长度
    /** 界面上步数滑块的实时值（API 极简模式读它，而不是滞后的 prefs） */
    @Volatile internal var stepsUi = 8
    /** 界面当前的尺寸（自定义滑块的实时值；API 极简模式用） */
    @Volatile internal var sizeUi = 0 to 0

    /** 第 9 项：每模型步数记忆键（微调再加 @名字） */
    internal fun stepsKey(model: String): String {
        val k = Advanced.kindOf(model); val c = Advanced.custom(k)
        return if (c.isEmpty()) "steps_$k" else "steps_$k@$c"
    }
    /** 模型的常规默认步数（换模型/恢复默认时用） */
    internal fun usualSteps(model: String): Int {
        val was = Advanced.kind; Advanced.kind = Advanced.kindOf(model)
        try { return when {
            model == "sdxl" -> 25
            model == "anima" -> Advanced.defaults().steps
            model == "krea" -> if (Advanced.custom("krea").isEmpty()) 8 else Advanced.defaults().steps
            model == "klein" || model == "klein9" -> Advanced.defaults().steps
            model == "moss" -> Advanced.defaults().steps
            else -> 8
        } } finally { Advanced.kind = was }
    }
    /** 第 9 项：每模型的比例/尺寸记忆（JSON：ratio / w / h）；MOSS 的默认是 1:1 1024×1024 */
    internal fun saveSizeMem(model: String, ratio: String, w: Int, h: Int) {
        prefs.edit().putString("size_m_$model", org.json.JSONObject().put("ratio", ratio).put("w", w).put("h", h).toString()).apply()
    }
    internal fun readSizeMem(model: String): org.json.JSONObject? {
        val raw = prefs.getString("size_m_$model", null) ?: return null
        return runCatching { org.json.JSONObject(raw) }.getOrNull()
    }
    /** 第 11 项：恢复当前模型的默认配置（步数 + 比例/尺寸；采样器/调度器/CFG 由 Advanced.resetSampling 处理） */
    internal fun resetModelDefaults() {
        val m = loraModel
        prefs.edit().remove(stepsKey(m)).putInt("steps", usualSteps(m)).apply()
        prefs.edit().remove("size_m_$m").apply()
        if (m == "moss") prefs.edit().putString("ratio_name", "1:1").putInt("size_w", 1024).putInt("size_h", 1024).apply()
        else prefs.edit().putString("ratio_name", "2:3").putInt("size_w", 0).putInt("size_h", 0).apply()
        Logs.add("defaults restored: $m steps ${usualSteps(m)}")
    }
    internal var lastBitmap: Bitmap? = null
    internal var lastFile: File? = null                 // the picture on screen, as a PNG in the app's cache: what Share sends
    internal var catPick: (() -> Unit)? = null           // the result's category dropdown follows the picture on screen
    internal val pending = ArrayList<File>()            // finished pictures not in the gallery yet: Save puts them there
    internal val shots = ArrayList<Pair<File, String?>>() // this session's pictures (and their PNG text), paged under the picture
    internal var shotAt = -1                            // which of them is on screen
    /** 历史文件 → 本会话主页缓存图（同一张图的两份：历史持久保存、主页仅本次会话）；历史删除时据此同步移除主页那份 */
    internal val historyShot = java.util.HashMap<File, File>()
    internal fun linkShot(shotCache: File, historyFile: File) { synchronized(historyShot) { historyShot[historyFile] = shotCache } }
    /** 主页会话图对应的历史文件（没有存历史时为 null）：预览/删除要以历史那份为准，两边才能同步 */
    internal fun historyTwinOf(shot: File): File? = synchronized(historyShot) { historyShot.entries.firstOrNull { it.value == shot }?.key }
    /** 历史里删了这张：主页会话列表同步移除；它若正显示在主页，就换成剩下的最后一张或清空 */
    internal fun removeShotForHistory(historyFile: File) {
        val cache = synchronized(historyShot) { historyShot.remove(historyFile) }
        if (cache != null) { synchronized(pending) { pending.remove(cache) }; runCatching { cache.delete() } }   // 主页那份缓存文件也删掉
        // shots 里既可能是缓存副本，也可能直接是历史文件（重启后恢复的会话没有映射）——两种都对上，缺一个就不同步
        val i = shots.indexOfFirst { it.first.path == historyFile.path || (cache != null && it.first.path == cache.path) }
        if (i < 0) { buttons(); return }
        shots.removeAt(i)
        if (shots.isEmpty()) {
            shotAt = -1; img.setImageBitmap(null); lastBitmap = null; lastFile = null; lastMeta = null
        } else {
            val wasShown = shotAt == i
            shotAt = when { shotAt > i -> shotAt - 1; else -> shotAt.coerceIn(0, shots.lastIndex) }
            if (wasShown) showShot((i - 1).coerceAtLeast(0), force = true) else buttons()
        }
    }
    internal lateinit var pager: LinearLayout; internal lateinit var pagerTv: TextView
    internal lateinit var saveBtn: TextView
    internal var favSeg: TextView? = null           // 图片操作组：收藏（随历史相册状态换字）
    internal var picDockBox: android.widget.FrameLayout? = null   // 屏幕底部固定区：图片操作三行（不被图片顶动、不随滚动）
    internal var picDockContent: android.widget.LinearLayout? = null
    internal var picDockFold: android.widget.TextView? = null     // 沉底按钮区折叠头（翻译卡形式）
    internal var dockPagerTvD: android.widget.TextView? = null    // 沉底分页文字（独立于传统 pagerTv）
    internal var dockCatBtn: android.widget.TextView? = null      // 沉底分类按钮（显示当前分类名）
    internal var picDockOpen = true                                // 折叠状态
    internal var picDot: View? = null               // 图片跳转按钮的呼吸灯
    internal var picDotAnim: android.animation.ValueAnimator? = null
    internal var upAlwaysSeg: TextView? = null      // 图片操作组：常驻放大（开关态换字）
    internal lateinit var tempTv: TextView
    internal var graph: Graph.G? = null                 // the node graph on screen (extended mode), null on the plain screen
    internal var graphView: GraphView? = null           // its view: which node is at work, and the last picture in the Image node
    internal var afterRun: (() -> Unit)? = null         // run once after a generation that made pictures (the graph's upscale)
    // the seed of the latest picture, kept across launches: "Fixed" puts it in the seed box
    internal var lastSeed: Long? = null
        get() = field ?: prefs.getLong("last_seed", -1L).takeIf { it >= 0 }
    internal var reportTv: TextView? = null             // "Report this picture": shown under a finished picture
    internal var lastScore = -1f                        // the content filter's score for the picture on screen
    internal var loraBtn: Button? = null                // "LoRA: <name> · 80%" on the main screen; opens the LoRA list
    internal var graphImageNode = 0                     // the Start image node a picked picture goes to
    internal var yueLenBtn: View? = null                // YuE2: the song's length (a label and its chips)
    internal fun yueSteps() = prefs.getInt("yue_steps", 32)
    internal fun yueSeconds() = prefs.getInt("yue_seconds", 0)   // 0: as long as the song the model writes
    internal val songs = Songs()
    // 翻译：提示词框引用 + 翻译前的原文（“恢复原文”用）
    internal var trBtnRef: android.widget.TextView? = null
    internal fun updateTrBtn() { trBtnRef?.text = if (trOrigText != null) tr(R.string.tr_restore) else tr(R.string.translate) }
    internal var promptEtRef: android.widget.EditText? = null
    internal var trOrigText: String? = null
    /** 把文本写进提示词框（翻译结果用） */
    internal fun trSetText(s: String) { promptEtRef?.let { it.setText(s); it.setSelection(s.length) } }
    /** 提示词滚动条：开 → 最多 18 行后框内滚动（外层 ScrollView 让出手势）；关 → 现有行为（随文本一直拉高） */
    internal fun applyPromptScroll(et: android.widget.EditText, on: Boolean) {
        et.maxLines = if (on) 18 else Int.MAX_VALUE
        et.isVerticalScrollBarEnabled = on
        // 焦点滚动交给外面自己算（见 RootScrollView）：系统默认会把整个 18 行的框塞进屏幕
        rootScroll?.manualFocusChild = if (on) et else null
        // 注意：不要设 isScrollbarFadingEnabled=false——Android 17 上该 View 没有 ScrollBarDrawable 时，重绘会 NPE 闪退
        //
        // 这一段的手势全部自己管（外层 ScrollView 一抢手势，框就永远滚不动）：
        //  1) 按下时框里能滚就 requestDisallowInterceptTouchEvent(true)，把外层挡在外面；
        //  2) 竖向滑动由框自己滚（吃掉 MOVE，免得 EditText 把拖动当成移光标/选字），灵敏度跟外面滚动区一样 1:1；
        //  3) 滚到头就停（不再橡皮筋，也就不会弹回来时抖一下）；
        //  4) 新手势开始前先停掉上一段惯性动画——不然两段动画会互相拉，滚起来一顿一顿的；
        //  5) 滑动/快划都不弹输入法：按下先挡住焦点，确认是点击才聚焦＋弹键盘；
        //  6) 选字要按满 700ms 且手指没动；点击时若有选区就收掉（退出多选）。
        et.setOnTouchListener(if (!on) null else { v, e ->
            val vv = v as android.widget.EditText
            val inner = vv.parent
            val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
            val fastPx = 1200f          // px/s：超过这个速度就算"划"，不是"点"
            fun disallow(b: Boolean) {
                inner?.requestDisallowInterceptTouchEvent(b)
                (inner?.parent as? android.view.ViewGroup)?.requestDisallowInterceptTouchEvent(b)
            }
            fun maxScroll(): Int {
                val text = vv.layout?.height ?: (vv.lineCount * vv.lineHeight)
                val content = vv.height - vv.paddingTop - vv.paddingBottom
                return maxOf(0, text - content)
            }
            var consume = false
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    // 上一段的惯性/回弹动画先停掉，不然会和这次手势抢着改 scrollY（滚起来会一顿一顿）
                    scrollAnim?.let { vv.removeCallbacks(it) }
                    scrollAnim = null
                    lastY = e.y; lastX = e.x; downY = e.y; downX = e.x
                    vel = 0f; lastT = System.currentTimeMillis(); dragging = false; held = false
                    scrollAcc = 0f; focusBlocked = false
                    if (vv.canScrollVertically(1) || vv.canScrollVertically(-1)) {
                        disallow(true)
                        // 先不让它拿到焦点：否则一碰就弹键盘，滑动时最烦（确认是点击再聚焦）
                        if (!vv.isFocused) { focusBlocked = true; vv.isFocusableInTouchMode = false }
                    }
                    // 系统的长按（400ms）太灵：滚动中也会误触发选字 → 取消它，改用我们自己的
                    vv.post { vv.cancelLongPress() }
                    pressHold?.let { vv.removeCallbacks(it) }
                    val hold = Runnable {
                        // 手指几乎没动过，才算长按（选字）；动过就是滑动，不选字
                        if (kotlin.math.abs(lastX - downX) + kotlin.math.abs(lastY - downY) <= px(2)) {
                            held = true
                            if (focusBlocked) { vv.isFocusableInTouchMode = true; vv.requestFocus(); focusBlocked = false }
                            vv.performLongClick()      // 选中词＋选字把手（跟系统长按一样，只是慢一点）
                        }
                    }
                    pressHold = hold
                    vv.postDelayed(hold, 700L)
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val y = e.y; val raw = lastY - y; val dx = lastX - e.x; lastY = y; lastX = e.x
                    val now = System.currentTimeMillis(); val dt = (now - lastT).coerceAtLeast(8L); lastT = now
                    val dy = raw                                        // 灵敏度：跟外面的滚动区一样 1:1
                    vel = (0.7f * vel + 0.3f * (dy * 1000f / dt)).coerceIn(-8000f, 8000f)   // px/s 平滑（限幅，免得轻轻一甩就飞出去）
                    val movedNow = kotlin.math.abs(lastX - downX) + kotlin.math.abs(lastY - downY)
                    if (movedNow > px(2)) {
                        // 动了就不是长按：系统的长按也取消掉（我们吃了 MOVE，系统自己收不到 MOVE）
                        pressHold?.let { vv.removeCallbacks(it) }
                        vv.cancelLongPress()
                    }
                    val fast = kotlin.math.abs(vel) > fastPx
                    if (!held && !dragging && (kotlin.math.abs(raw) > slop || fast) && kotlin.math.abs(raw) > kotlin.math.abs(dx)) {
                        dragging = true; pressHold?.let { vv.removeCallbacks(it) }; disallow(true)
                    }
                    if (dragging) {
                        val max = maxScroll()
                        scrollAcc += dy
                        val step = scrollAcc.toInt(); scrollAcc -= step     // 小数累积：不会一卡一顿
                        val yy = (vv.scrollY + step).coerceIn(0, max)       // 到头就停，不越界（越界会被系统拉回来，看着像抖）
                        if (yy != vv.scrollY) vv.scrollY = yy
                        consume = true
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    pressHold?.let { vv.removeCallbacks(it) }
                    val blocked = focusBlocked
                    if (focusBlocked) { vv.isFocusableInTouchMode = true; focusBlocked = false }
                    val moved = kotlin.math.abs(e.y - downY) + kotlin.math.abs(e.x - downX)
                    val quick = kotlin.math.abs(vel) > fastPx     // 又短又快的划动：不是点击，绝不弹键盘
                    if (!held && !dragging && !quick && e.actionMasked == android.view.MotionEvent.ACTION_UP && moved < px(4)) {
                        // 是点击（不是滑动）：收掉选区（退出多选）、聚焦、弹键盘、光标放到点到的地方
                        if (vv.hasSelection()) vv.setSelection(vv.getSelectionEnd())
                        vv.requestFocus()
                        val lay = vv.layout
                        var lineIdx = -1
                        if (lay != null && lay.height > 0) {
                            val off = vv.getOffsetForPosition(e.x, e.y)
                            if (off >= 0) {
                                vv.setSelection(off.coerceIn(0, vv.text?.length ?: 0))
                                lineIdx = lay.getLineForOffset(off)
                                // 点到的那一行停在框里偏上的位置，别贴在底边（底边会被底栏/键盘盖住）
                                val viewH = vv.height - vv.paddingTop - vv.paddingBottom
                                val target = lay.getLineTop(lineIdx) - (viewH * 0.35f).toInt()
                                vv.scrollTo(0, target.coerceIn(0, maxOf(0, lay.height - viewH)))
                            }
                        }
                        focusLine = lineIdx
                        vv.post { try { imm?.showSoftInput(vv, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) } catch (_: Throwable) {} }
                        // 键盘弹起后外面要滚一点，让这一行留在可见区（慢慢滚，不钉住上面的模型行）
                        vv.postDelayed({ ensureFocusLineVisible() }, 260)
                    } else if (dragging && e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        val max = maxScroll()
                        if (kotlin.math.abs(vel) > 200f) {
                            // 惯性：速度衰减，滚出内容范围或速度耗尽即停（方向跟手指一致）
                            // 松手后继续滚的幅度放大（×2.2）：一次滑动能多带一大段，少滑几次、少误触
                            val sc = android.widget.OverScroller(vv.context)
                            sc.fling(0, vv.scrollY, 0, (vel * 2.2f).toInt(), 0, 0, 0, max)
                            val ticks = object : Runnable {
                                override fun run() {
                                    if (sc.computeScrollOffset()) { vv.scrollY = sc.currY.coerceIn(0, max); vv.postOnAnimation(this) }
                                    else scrollAnim = null
                                }
                            }
                            scrollAnim = ticks
                            vv.postOnAnimation(ticks)
                        }
                    }
                    dragging = false; held = false
                    disallow(false)
                }
            }
            consume
        })
        et.requestLayout()
    }
    internal var imgStartBtn: Button? = null            // Krea 2 / Anima: img2img's start picture
    internal var denoiseBtn: View? = null               // and how much of it is redrawn
    /** the start picture(s) as small thumbnails under their button: what was picked is seen */
    internal var startThumbs: LinearLayout? = null
    /** fills [startThumbs] from the files the current model takes; hidden when there are none */
    internal fun startThumbsRefresh() {
        val box = startThumbs ?: return; box.removeAllViews()
        runCatching {
        val files = if (loraModel == "yue" || noStart() && !editMode()) emptyList() else imgRefs()
        val hh = if (files.size <= 1) px(280) else px(150)      // a single start picture is looked at, references are a row
        val klein = editMode()
        for (f in files) thumbOf(f, hh)?.let { b ->
            val iv = ImageView(this).apply { setImageBitmap(b); adjustViewBounds = true; maxHeight = hh; maxWidth = if (files.size <= 1) px(520) else px(160) }
            peekOnHold(iv, f)
            // ✂ on each: cut it with the finger
            fun badge(t: String, what: String, on: () -> Unit) = TextView(this).apply { text = t; textSize = 15f; setTextColor(android.graphics.Color.WHITE); gravity = Gravity.CENTER
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0xB0000000.toInt()) }
                contentDescription = what; setOnClickListener { if (!running) on() } }
            val cut = badge("✂", tr(R.string.crop_this)) { cropDialog(f) }
            // each picture has its own ✕ (Klein: one reference can go without picking the others again; img2img: back to text to image)
            val x = TextView(this).apply { text = "✕"; textSize = 15f; setTextColor(android.graphics.Color.WHITE); gravity = Gravity.CENTER
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0xB0000000.toInt()) }
                contentDescription = tr(if (klein) R.string.remove_this_reference else R.string.start_image_remove)
                setOnClickListener { if (!running) { if (klein) removeRef(f) else { imgRefs().forEach { it.delete() }; imgMask().delete() }; EncKeep.forget(); route() } } }
            box.addView(android.widget.FrameLayout(this).apply { setPadding(0, 0, px(8), 0); addView(iv)
                addView(x, android.widget.FrameLayout.LayoutParams(px(30), px(30), Gravity.TOP or Gravity.END).apply { setMargins(px(4), px(4), px(4), px(4)) })
                addView(cut, android.widget.FrameLayout.LayoutParams(px(30), px(30), Gravity.TOP or Gravity.START).apply { setMargins(px(4), px(4), px(4), px(4)) }) })
        }
        box.visibility = if (box.childCount > 0) View.VISIBLE else View.GONE
        }
    }
    /** a start or reference picture held down shows big in the middle of the screen, and goes when let go */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun peekOnHold(v: View, f: File) {
        var pop: android.widget.PopupWindow? = null
        v.setOnTouchListener { _, e -> when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { val dm = resources.displayMetrics
                val big = thumbOf(f, (dm.heightPixels * 0.8).toInt()) ?: return@setOnTouchListener false
                val iv = ImageView(this).apply { setImageBitmap(big); adjustViewBounds = true; maxWidth = (dm.widthPixels * 0.94).toInt(); maxHeight = (dm.heightPixels * 0.8).toInt() }
                pop = android.widget.PopupWindow(android.widget.FrameLayout(this).apply { setBackgroundColor(0xCC000000.toInt())
                    addView(iv, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)) },
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, false).apply { showAtLocation(v, Gravity.CENTER, 0, 0) }
                v.parent?.requestDisallowInterceptTouchEvent(true); true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pop?.dismiss(); pop = null; true }
            else -> true } }
    }
    /** Klein's three reference slots in order: imgStart first, then the two after it */
    /** Pictures picked with their albums in view and no permission asked: the system photo picker (Android 13 and later), else the
     *  gallery app's pick, else the file picker. Only the picked pictures reach the app. */
    internal fun pickPictures(max: Int, code: Int) {
        val tries = mutableListOf<Intent>()
        if (android.os.Build.VERSION.SDK_INT >= 33) tries += Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
            .apply { if (max > 1) putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(max, android.provider.MediaStore.getPickImagesMaxLimit())) }
        tries += Intent(Intent.ACTION_PICK).setDataAndType(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, max > 1)
        tries += Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, max > 1)
        for (t in tries) if (runCatching { startActivityForResult(t, code) }.isSuccess) return
        Logs.add("no picture picker")
    }
    internal fun refSlots() = listOf(imgStart(), File(cacheDir, "img_ref2.img"), File(cacheDir, "img_ref3.img"))
    /** one reference out, the rest moved up so they stay in the first slots (imgStart is always the first reference) */
    internal fun removeRef(f: File) {
        if (f == imgStart()) imgMask().delete()          // a mask belongs to the picture it was painted on
        f.delete()
        val s = refSlots(); s.filter { it.isFile }.forEachIndexed { i, g -> if (g != s[i]) g.renameTo(s[i]) }
        if (noStart() && imgRefs().isEmpty()) prefs.edit().remove("start_mode_$loraModel").apply()   // a start picture picked for another model later is not an edit here
        Logs.add("reference removed: ${imgRefs().size} left")
    }
    /** a small copy of a picture file (about [h] pixels high), decoded subsampled */
    internal fun thumbOf(f: File, h: Int): android.graphics.Bitmap? = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
        var s = 1; while (o.outHeight / (s * 2) >= h) s *= 2
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()
    /** a picked photo turned upright: a camera's JPEG keeps its rotation in EXIF, which BitmapFactory ignores (a portrait photo went
     *  in on its side once); rewritten in place as a JPEG only when it has one */
    internal fun upright(f: File) { runCatching {
        val r = android.media.ExifInterface(f.absolutePath).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)
        val m = android.graphics.Matrix()
        when (r) { android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f); android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                   android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f); android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                   android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                   android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                   android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
                   else -> return }
        val b = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: return
        val u = android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true); b.recycle()
        f.outputStream().use { o -> u.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, o) }; u.recycle()
        Logs.add("start image turned upright (EXIF $r)")
    }.onFailure { Logs.add("start image upright: ${it.message}") } }
    internal fun imgStart() = File(cacheDir, if (apiTask != null) "img_start.api_none" else "img_start.img")   // a picture asked for over the local API: none
    /** Klein's reference pictures: the start image and up to two more (a multiple pick) */
    internal fun imgRefs() = if (apiTask != null) emptyList() else listOf(imgStart(), File(cacheDir, "img_ref2.img"), File(cacheDir, "img_ref3.img")).filter { it.isFile }
    /** the start picture's button: img2img's start for Krea 2 / Anima, the reference to edit for FLUX.2 Klein (KleinGen.Ref) */
    /** whether [model] (Krea 2, Klein) takes its start pictures as references to edit (up to 3) or one start picture for img2img;
     *  chosen with the chip under the start image. Klein edits by default; Krea 2 edits only with its edit files installed */
    internal fun canEdit(model: String) = model.startsWith("klein") || model == "krea" && KREA_EDIT && KreaEdit.present(models.root) || model != "yue" && MageGen.present(models.root)
    /** Mage-Flow does the edits of every picture model but Klein: it is a model of its own, whichever one is on screen */
    internal fun mageEdits(model: String = loraModel) = !model.startsWith("klein") && editMode(model) && MageGen.present(models.root)
    /** models with no img2img here: their pictures are references for an edit, or not used. No mode chip: it edits while it has a picture picked for it */
    internal fun noStart(model: String = loraModel) = model == "zimage" || model == "sdxl"
    internal fun editMode(model: String = loraModel) = canEdit(model) && (!noStart(model) || imgStart().isFile) && (onlyEdits(model) || prefs.getString("start_mode_$model", if (model.startsWith("klein")) "edit" else "img2img") == "edit")
    internal var startModeRow: View? = null
    internal var keepRow: View? = null     // Klein editing: the result whole, or only what changed put onto the reference
    // the button says what a tap does (add, change), not what is there: "none" on a button that turned img2img on read backwards.
    // A picture goes with the ✕ on its thumbnail
    internal fun startLabel(): String = if (editMode() || noStart())
        (if (editMode()) imgRefs().size else 0).let { n -> when { n == 0 -> tr(R.string.reference_add_none)
            n < 3 -> tr(R.string.reference_add_more).format(n); else -> tr(R.string.reference_pictures_edit_d).format(n) } }
        else if (imgStart().isFile) tr(R.string.start_image_change)
        else tr(R.string.start_image_add)
    internal fun denoisePct() = prefs.getInt("denoise", 60)
    internal var maskBtn: Button? = null                // inpaint: the mask painted on the start picture
    internal var refBoxV: View? = null                  // MOSS-Image: a character reference (SnapRef, MainRef.kt)
    internal var fitBtn: View? = null                   // cut the picture to the frame, or fit it in and draw the rest (outpaint)
    internal fun imgMask() = File(cacheDir, if (apiTask != null) "img_mask.api_none" else "img_mask.png")
    internal fun imgFit() = prefs.getBoolean("img_fit", false)
    internal var resultRows: List<View> = emptyList()   // the picture's category, Save / Share, x2 / start from it (buttons() hides them with no picture)
    internal var negEt: EditText? = null                // the extended mode's negative prompt box (shows the current model's negative)
    internal var loraModel = "krea"                     // the model the main screen shows, which is whose LoRAs are listed
    /** rebuilds the extended settings in place (set by the drawer): a model change must not leave the last model's sampler shown */
    internal var extRefill: (() -> Unit)? = null
    /** 模型导入时主界面之外的进度弹窗（downloadModel 的下载进度也要更新它） */
    @Volatile internal var jobProgress: BusyDialog? = null
    // 提示词框内滚动的手势状态
    private var lastY = 0f; private var lastX = 0f; private var vel = 0f; private var lastT = 0L; private var dragging = false
    private var held = false; private var pressHold: Runnable? = null
    private var downX = 0f; private var downY = 0f; private var scrollAcc = 0f; private var focusBlocked = false
    /** 提示词框的惯性动画（新手势开始前要停掉它，不然两段动画互相拉） */
    private var scrollAnim: Runnable? = null
    /** 刚点到的那一行（聚焦后外面要把它留在可见区） */
    private var focusLine = -1
    internal lateinit var memTv: TextView               // free memory, shown for the model whose speed depends on it
    internal var lastMeta: String? = null
    /** a seed for the seed box when the screen is next built (a picture's settings read back: MainSettings.applyPictureMeta) */
    internal var pendingSeed: Long? = null

    internal lateinit var statusTv: TextView
    internal lateinit var bar: ProgressBar
    /** 对话页同步主页进度/状态用：主页还没建好时返回 null，不碰未初始化的 lateinit */
    internal fun mainBarOrNull(): ProgressBar? = if (this::bar.isInitialized) bar else null
    internal fun mainStatusOrNull(): TextView? = if (this::statusTv.isInitialized) statusTv else null
    /** one cell per block while a model is converted or a LoRA baked into the weights */
    internal lateinit var grid: BlockGrid
    internal lateinit var lockTv: TextView      // shown while generating: a locked screen puts the app on the slow cores
    internal lateinit var askTv: TextView       // after the first couple of pictures on a trial chip: offers to send the log
    internal lateinit var img: ImageView
    internal lateinit var goBtn: Button
    internal var extraBtns = listOf<TextView>()
    /** What the system back gesture does on the current screen (null = leave the app). */
    internal var onBack: (() -> Unit)? = null
    @Deprecated("the simple back hook is enough for one activity") override fun onBackPressed() { onBack?.invoke() ?: super.onBackPressed() }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        lastFile?.let { out.putString("last", it.absolutePath) }
        lastMeta?.let { out.putString("last_meta", it) }      // the picture's settings: the viewer's information and "use these settings"
    }

    internal val dp get() = resources.displayMetrics.density
    internal fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        val t0 = android.os.SystemClock.uptimeMillis()   // 启动耗时：各阶段写进日志，设置里可查看/发送
        // 崩溃自录：任何未捕获异常把栈写进 Download/metheus_crash.txt（桥可直接读），再交给系统默认处理
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val cv = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "metheus_crash.txt")
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain") }
                contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)?.let { u ->
                    contentResolver.openOutputStream(u)?.use { o ->
                        o.write((Logs.all() + "\n==== crash ====\n" + android.util.Log.getStackTraceString(e)).toByteArray()) } }
            }
            prev?.uncaughtException(t, e)
        }
        // the light look: its platform theme (the dialogs, the window behind the first frame) before anything is drawn
        Look.load(this); setTheme(Look.style)
        super.onCreate(savedInstanceState)
        instance = this                      // mod: the local API needs the screen's fields (prefs, models, generate)
        History.onDelete = { hf -> if (instance === this) runOnUiThread { removeShotForHistory(hf) } }
        ApiService.ensure(this)              // mod: keep 127.0.0.1:<api_port> answering in the background
        if (prefs.getBoolean("api_overlay", false)) ApiOverlay.show(this)   // mod: 1x1 window kept from the last run
        Folders.decide(this)   // before the terms screen: whether this phone used the app as Kroma
        // through decorView, which makes the window's decor first: window.insetsController before it exists threw (a NullPointerException
        // in PhoneWindow) and the app closed on every start once the light look was on
        // 亮/暗都显式声明系统栏外观：只设亮色分支时，浅色切回深色会遗留亮色图标/白底
        if (Build.VERSION.SDK_INT >= 30) {
            val light = if (Look.light) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0
            window.decorView.windowInsetsController?.setSystemBarsAppearance(light, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        } else @Suppress("DEPRECATION") {
            val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = if (Look.light) light else 0
        }
        themeSystemBars()   // 状态栏/导航栏底色：暗色纯黑（ROM 无视主题色时残留的白色顶条）
        Logs.init(this); Lang.load(this)
        // the phone's storage not there (null even after waiting): say so instead of closing
        models = runCatching { Models(this) }.getOrElse { e ->
            Logs.add("models: ${e.message}")
            setContentView(TextView(this).apply { text = tr(R.string.storage_unavailable); setPadding(48, 160, 48, 48); textSize = 16f }); return }
        Logs.add("启动：基础初始化 ${android.os.SystemClock.uptimeMillis() - t0} ms")
        LoraBrowse.apiKey = prefs.getString("civitai_key", null)
        // debug builds only: a files/no_filter marker turns the prompt and picture checks off
        EncKeep.init(this)
        Safety.off = BuildConfig.DEBUG && File(filesDir, "no_filter").exists()
        Advanced.init(this); Advanced.defaultsOf = { Custom.defaults(models.root, it) }; Advanced.mergedOf = { Custom.merged(models.root, it) }
        LocalApi.act = this; ApiService.ensure(this)   // mod: 8081 常驻（我们的 ApiServer）
        // the pictures waiting (Pictures): kept ones come back on every start, temporary ones only on a recreate (the light/dark
        // switch), which is this session. The list under the picture and the ones not saved yet are read back, the newest on screen
        // (a recreate keeps the one that was on screen)
        if (savedInstanceState == null || Pictures.kept(this)) Pictures.onStart(this)
        reloadPictures(savedInstanceState?.getString("last"), savedInstanceState?.getString("last_meta"))
        Thread.setDefaultUncaughtExceptionHandler { _, e -> Logs.add("CRASH ${e.stackTraceToString().take(4000)}"); android.os.Process.killProcess(android.os.Process.myPid()) }
        // only when not granted yet: asking again opened the system's permission screen over the app for a moment on every start (a flicker)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        route()
        Logs.add("启动：总耗时 ${android.os.SystemClock.uptimeMillis() - t0} ms")
        // a recreate (the light/dark switch) keeps the launch intent: running the debug hooks again would repeat its test job
        if (savedInstanceState == null) Hooks.onStart?.invoke(this)
        // made again from the theme window (a colour, light mode): the window is back on the new screen
        if (AppIcon.reopen) { AppIcon.reopen = false; window.decorView.post { if (!isFinishing && !isDestroyed) themeDialog() } }
    }

    internal fun route() = run { animaVer = runCatching { models.ver("anima") }.getOrDefault("1.1") }.let { when {
        !prefs.contains("lang") -> language()
        !prefs.getBoolean("agreed_terms_2", false) -> gate()
        chip == null -> unsupported()
        !models.ready(chip!!) && !prefs.getBoolean("setup_later", false) -> setup()
        else -> { main(); askExtendedOnce() }
    } }
    /** once, on the first main screen (a new install, or an update to this version): extended mode, what it adds and why some values
     *  stay fixed -- users who never found the switch in Settings read the app as having nothing to adjust */
    private fun askExtendedOnce() = askExtended(false)
    internal fun askExtended(force: Boolean) {
        if (Advanced.on || (!force && prefs.getBoolean("ext_asked", false))) return
        prefs.edit().putBoolean("ext_asked", true).apply()
        AlertDialog.Builder(this).setTitle(tr(R.string.ext_ask_title)).setMessage(tr(R.string.ext_ask_msg))
            .setPositiveButton(tr(R.string.ext_ask_on)) { _, _ -> if (!running) { Advanced.on = true; Logs.add("advanced mode true (first ask)"); route() } }
            .setNegativeButton(tr(R.string.ext_ask_later)) { _, _ -> Logs.add("advanced mode: not now (first ask)") }.show()
    }

    // ---------------------------------------------------------------- small view helpers
    // the dark or the light set (Look), read each time a view is made: a switch recreates the activity
    internal val BG get() = Look.bg; internal val CARD get() = Look.card; internal val FIELD get() = Look.field
    internal val INK get() = Look.ink; internal val MUTED get() = Look.muted; internal val ACCENT get() = Look.accent   // the icon's orange
    /** 淡淡的边框色（模型列表项 / 删除列表用） */
    internal val HAIR get() = if (Look.light) 0x22000000 else 0x33FFFFFF
    internal fun round(color: Int, r: Int = 14) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = px(r).toFloat() }
    internal fun stack(pad: Int, gap: Int, views: Array<out View>) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(px(pad), px(pad), px(pad), px(pad))
        views.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i < views.size - 1) bottomMargin = px(gap) }) }
    }
    internal fun column(vararg views: View) = stack(18, 14, views)
    /** 顶部的小按钮（历史 / 设置） */
    internal fun smallTop(label: String, on: () -> Unit) = button(label, on).apply {
        setTextSize(11f); minHeight = 0; minimumHeight = 0; setPadding(px(8), px(4), px(8), px(4))
    }

    /** A rounded panel that groups related controls. */
    internal fun card(vararg views: View) = stack(16, 10, views).apply { background = round(CARD, 18) }
    /** One scroll view for the app's life: a new screen replaces what is in it (making a new one each time blanked the window for a
     *  frame -- a flicker on every switch -- and threw the scroll position away). The same screen rebuilt keeps its place. */
    internal var rootScroll: RootScrollView? = null
    internal var rootFrame: FrameLayout? = null
    internal var bottomBar: LinearLayout? = null
    internal var shownKind = ""
    /** set just before [show] by a screen that is rebuilt in place (the main one), so it keeps its scroll position */
    internal var nextKind = ""
    /** set by the main screen just before [show]: the bar fixed at the foot (delete, Generate), out of the scroll so Generate is
     *  never a scroll away however long the settings get. Other screens have none. It steps aside while the keyboard is up */
    internal var dock: View? = null
    private var dockBox: android.widget.FrameLayout? = null
    private var imeUp = false
    /** 外面滚动区慢慢滚到目标（系统自带的 smoothScroll 太快，看着像卡了一下） */
    private fun slowScrollOuter(sv: android.widget.ScrollView, delta: Int) {
        val to = sv.scrollY + delta
        if (to == sv.scrollY) return
        val sc = android.widget.OverScroller(this)
        sc.startScroll(0, sv.scrollY, 0, to - sv.scrollY, 450)
        val r = object : Runnable {
            override fun run() { if (sc.computeScrollOffset()) { sv.scrollTo(0, sc.currY); sv.postOnAnimation(this) } }
        }
        sv.postOnAnimation(r)
    }

    /** 把刚点到的那一行留在可见区（底栏/键盘上面）：只动一点点 */
    private fun ensureFocusLineVisible() {
        val sv = rootScroll ?: return
        val vv = promptEtRef ?: return
        val line = focusLine
        if (line < 0) return
        val lay = vv.layout ?: return
        if (!vv.isAttachedToWindow || !sv.isAttachedToWindow) return
        val a = IntArray(2); vv.getLocationInWindow(a)
        val b = IntArray(2); sv.getLocationInWindow(b)
        val lineTop = a[1] + vv.getTotalPaddingTop() + lay.getLineTop(line) - vv.scrollY
        val lineBot = a[1] + vv.getTotalPaddingTop() + lay.getLineBottom(line) - vv.scrollY
        val top = b[1] + px(10)
        val bot = b[1] + sv.height - px(10)
        val delta = when {
            lineTop < top -> lineTop - top
            lineBot > bot -> lineBot - bot
            else -> 0
        }
        if (delta != 0) slowScrollOuter(sv, delta)
    }

    internal fun show(content: View) {
        val kind = nextKind; nextKind = ""
        val sv = rootScroll ?: RootScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(BG) }.also { rootScroll = it
            val box = android.widget.FrameLayout(this).apply { setBackgroundColor(BG) }; dockBox = box
            picDockBox = android.widget.FrameLayout(this).apply { setBackgroundColor(BG) }
            setContentView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(BG)
                addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(picDockBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                setOnApplyWindowInsetsListener { v, ins ->
                    val up = ins.isVisible(android.view.WindowInsets.Type.ime())
                    // the keyboard gone, the text box lets go of the cursor: kept, every later change on the screen pulled the page back up to it
                    if (up != imeUp) { imeUp = up; v.post { dockShow(); if (!imeUp) (currentFocus as? EditText)?.clearFocus() } }
                    v.onApplyWindowInsets(ins) } }) }
        val y = if (kind.isNotEmpty() && kind == shownKind) sv.scrollY else 0; shownKind = kind
        sv.removeAllViews(); sv.addView(content)
        picDockBox?.let { b -> b.removeAllViews(); if (kind == "main") picDockContent?.let { c -> (c.parent as? ViewGroup)?.removeView(c); b.addView(c) } }
        val d = dock; dock = null
        dockBox?.let { b -> b.removeAllViews(); if (d != null) { (d.parent as? ViewGroup)?.removeView(d); b.addView(d) } }
        dockShow()
        // back to its place once laid out and before it is drawn; once more after what the first layout sets off
        if (y > 0) { sv.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean { sv.viewTreeObserver.removeOnPreDrawListener(this); sv.scrollTo(0, y); return true } }); sv.post { sv.scrollTo(0, y) } }
    }
    private fun dockShow() { dockBox?.let { it.visibility = if (it.childCount > 0 && !imeUp) View.VISIBLE else View.GONE } }
    internal fun text(s: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(INK); if (bold) setTypeface(typeface, Typeface.BOLD); setLineSpacing(0f, 1.2f)
    }
    /** Secondary text: captions, hints, figures. */
    internal fun note(s: String, size: Float = 13f) = text(s, size).apply { setTextColor(MUTED) }
    internal fun styled(b: Button, fill: Int, ink: Int) = b.apply {
        isAllCaps = false; textSize = 15f; setTextColor(enabledInk(ink)); background = ripple(round(fill)); stateListAnimator = null
        // some room above and below: a label wrapped onto two lines (long languages) no longer touches the edges
        minHeight = px(50); minimumHeight = px(50); setPadding(px(18), px(8), px(18), px(8))
    }
    /** The one main action of a screen. */
    internal fun primary(s: String, on: () -> Unit) = styled(Button(this), ACCENT, Look.onAccent).apply { text = s; setTypeface(typeface, Typeface.BOLD)
        // the main action also answers in the hand (the system's own touch setting decides whether it vibrates; no permission)
        setOnClickListener { it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); on() } }
    internal fun button(s: String, on: () -> Unit) = styled(Button(this), FIELD, INK).apply { text = s; setOnClickListener { on() } }
    internal fun field(e: EditText) = e.apply { background = round(FIELD, 12); setPadding(px(14), px(12), px(14), px(12)); setTextColor(INK); setHintTextColor(MUTED); textSize = 15f }
    internal fun check(s: String, on: Boolean = false) = CheckBox(this).apply { text = s; isChecked = on; setTextColor(INK); textSize = 15f; buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT) }
    /** The dock's progress line: tells [onVis] when it shows or hides (its row follows it when the temperatures are off) */
    internal class DockBar(ctx: android.content.Context) : ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal) {
        var onVis: ((Int) -> Unit)? = null
        override fun setVisibility(v: Int) { super.setVisibility(v); onVis?.invoke(v) }
    }
    internal fun progress() = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressTintList = android.content.res.ColorStateList.valueOf(ACCENT); progressBackgroundTintList = android.content.res.ColorStateList.valueOf(FIELD)
    }
    /** Views side by side: the first takes the room that is left, the rest keep their own width. */
    internal fun line(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        views.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(if (i == 0) 0 else ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, if (i == 0) 1f else 0f).apply { if (i > 0) marginStart = px(10) }) }
    }
    /** [chips] in one row that scrolls sideways, every chip the same width, that of the widest label at full size: no label is
     *  shrunk or cut however many there are or how long the language makes them (the quiet look) */
    internal fun scrollChips(labels: List<String>, start: Int, textSp: Float = 14f, onPick: (Int) -> Unit = {}): Pair<View, () -> Int> {
        var sel = start.coerceIn(0, maxOf(0, labels.size - 1))
        val pt = android.graphics.Paint().apply { typeface = Typeface.DEFAULT_BOLD; textSize = textSp * resources.displayMetrics.scaledDensity }
        val w = maxOf(px(92), (labels.maxOfOrNull { pt.measureText(it) } ?: 0f).toInt() + px(28))
        val views = ArrayList<TextView>()
        fun paint() = views.forEachIndexed { i, v ->
            v.background = ripple(round(FIELD, 12).apply { if (i == sel) setStroke(px(1) + 1, ACCENT) }, 12)
            v.setTextColor(if (i == sel) ACCENT else INK); v.setTypeface(null, if (i == sel) Typeface.BOLD else Typeface.NORMAL) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        labels.forEachIndexed { i, s ->
            val v = TextView(this).apply { text = s; textSize = textSp; gravity = Gravity.CENTER; setSingleLine(); setPadding(px(14), px(11), px(14), px(11))
                setOnClickListener { sel = i; paint(); onPick(i) } }
            views.add(v); row.addView(v, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = px(6) })
        }
        paint()
        val sv = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row)
            // the chosen one in view when it starts past the edge
            post { views.getOrNull(sel)?.let { v -> if (v.right > width) scrollTo(v.left - px(6), 0) } } }
        return sv to { sel }
    }
    /** One choice out of a few, as a row of equal chips (the platform dropdown does not follow the app's colours). Returns the row and a reader of the chosen index. */
    internal fun chips(labels: List<String>, start: Int, quiet: Boolean = false, perRow: Int = labels.size, textSp: Float = 14f, onSet: ((Int) -> Unit) -> Unit = {}, onPick: (Int) -> Unit = {}): Pair<LinearLayout, () -> Int> {
        var sel = start.coerceIn(0, maxOf(0, labels.size - 1))
        val views = ArrayList<TextView>()
        fun paint() = views.forEachIndexed { i, v ->
            // quiet: the choice is marked by an outline and the accent as ink, for a row that must not compete with the main button
            v.background = ripple(round(if (i == sel && !quiet) ACCENT else FIELD, 12).apply { if (i == sel && quiet) setStroke(px(1) + 1, ACCENT) }, 12)
            v.setTextColor(if (i != sel) INK else if (quiet) ACCENT else Look.onAccent)
            v.setTypeface(null, if (i == sel) Typeface.BOLD else Typeface.NORMAL)
        }
        onSet { i -> sel = i.coerceIn(0, maxOf(0, labels.size - 1)); paint() }   // 外部切换（如换模型恢复该模型的比例）时更新高亮
        // more labels than fit side by side go on further rows of the same width
        val per = perRow.coerceAtLeast(1); val rows = ArrayList<LinearLayout>()
        val box = LinearLayout(this).apply { orientation = if (labels.size > per) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        labels.forEachIndexed { i, s ->
            if (labels.size > per && i % per == 0) rows.add(LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }.also {
                box.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = px(6) }) })
            val v = TextView(this).apply { text = s; textSize = textSp; gravity = Gravity.CENTER; setSingleLine(); setPadding(px(4), px(11), px(4), px(11))
                setOnClickListener { sel = i; paint(); onPick(i) }
                // a label wider than its cell (long languages) gets a smaller size instead of being cut, measured in bold (the chosen look)
                addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
                    val avail = r - l - paddingLeft - paddingRight; if (avail <= 0) return@addOnLayoutChangeListener
                    val pt = android.graphics.Paint(paint).apply { typeface = Typeface.DEFAULT_BOLD }; val k = resources.displayMetrics.scaledDensity
                    var sp = textSp; while (sp > 9f && pt.apply { textSize = sp * k }.measureText(s) > avail) sp -= 0.5f
                    if (kotlin.math.abs(textSize - sp * k) > 0.5f) post { textSize = sp } } }
            views.add(v); (rows.lastOrNull() ?: box).addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i % per > 0) marginStart = px(6) })
        }
        paint(); return box to { sel }
    }
    internal fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(px(10), 1) }; showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        views.forEach { v -> addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    }
    internal fun gb(n: Long) = if (n >= 1_000_000_000L) "%.1f GB".format(n / 1e9) else "%.0f MB".format(n / 1e6)
    internal fun asset(name: String) = assets.open(name).use { it.readBytes().toString(Charsets.UTF_8) }

    // ---------------------------------------------------------------- generation
    internal val RATIOS = listOf(Triple("1:1", 1024, 1024), Triple("2:3", 832, 1216), Triple("3:2", 1216, 832), Triple("3:4", 896, 1152),
        Triple("4:3", 1152, 896), Triple("9:16", 768, 1344), Triple("16:9", 1344, 768))
    internal var sizeW = 0; internal var sizeH = 0      // the two size sliders' (0 = not set yet: the ratio's size, sizeOf); free ratio, see curSize

    internal fun main() {
        onBack = null; graph = null; sizeW = prefs.getInt("size_w", 0); sizeH = prefs.getInt("size_h", 0)
        // no model on this phone yet (downloading was put off): the whole screen anyway, to look around, with a panel at the top that
        // says so and leads to the downloads; drawing says the same
        val noModels = !uiPreview && !hasAnyModel()
        val noModelPanel = if (!noModels) null else card(
            note(tr(R.string.no_model_on_this_phone_yet)),
            primary(tr(R.string.download_models)) { setup() })
        val promptEt = EditText(this).apply { hint = tr(R.string.describe_the_picture_in_english); minLines = 4; gravity = Gravity.TOP
            setText(prefs.getString("prompt", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        promptEtRef = promptEt
        applyPromptScroll(promptEt, prefs.getBoolean("prompt_scroll", false))
        // YuE2: the prompt box takes the style tags and this one the lyrics (with [Verse] / [Chorus] markers), shown only for it
        val lyricsEt = EditText(this).apply {
            hint = tr(R.string.lyrics_in_parts_marked_verse_chorus)
            minLines = 8; gravity = Gravity.TOP; setText(prefs.getString("lyrics", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        val lyricsBox = field(lyricsEt).apply { visibility = View.GONE }
        val songTitleBox = field(EditText(this).apply { hint = tr(R.string.song_title_hint); setSingleLine(); setText(prefs.getString("song_title", ""))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { prefs.edit().putString("song_title", e.toString()).apply() }
            }) }).apply { visibility = View.GONE }
        // the negative prompt (extended mode): the image models' CFG; YuE2 has none, so it is hidden there. Folds under its title
        val negBox = negativeBox().takeIf { Advanced.on }
        // How long the prompt is, counted with the model's own tokenizer as it is typed. The limit is the text rows
        // of the chosen shape (the image rows a shape leaves unused carry text too, so it differs by ratio) less
        // the chat template's closing tokens: what is over it never reaches the picture.
        val lenTv = note("", 12f)

        var limit = 123
        val counter = java.util.concurrent.Executors.newSingleThreadExecutor()
        var tok: QwenTok? = null
        fun count() {
            val raw = promptEt.text.toString()                 // 输入框原文（用来判断统计结果是否已过期）
            val text = expandPromptFor(loraModel, raw)        // 关键词展开后的最终文本：统计它的长度
            counter.execute {
                val t = tok ?: runCatching { QwenTok(File(models.root, "tok")) }.getOrNull()?.also { tok = it } ?: return@execute
                val n = t.encode(text).size
                runOnUiThread { if (promptEt.text.toString() == raw) {
                    // 不设上限：≤500 绿（最优区间）、≤1000 黄（可用，变慢）、>1000 红（很慢，慎用）
                    lenTv.text = tr(R.string.length, n, limit)
                    lenTv.setTextColor(when {
                        n <= limit -> MUTED
                        n <= 1000 -> 0xFFB58A2B.toInt()   // 琥珀黄
                        else -> ACCENT
                    }) } }
            } }
        promptEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { count() }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {} })
        // 注入关键词在输入框里用生成按钮的强调色标出来（模板变化后也重画）
        promptEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { highlightPromptKeywords(promptEt) }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {} })
        highlightPromptKeywords(promptEt)
        promptRecount = { count() }
        count()

        count()
        // 4..16; SDXL 4..30 (its base model is not a turbo model and wants about 25); advanced mode 4..50 (a fine-tune that is
        // not a turbo model wants about 30). The slider's max is set again as the model changes
        // the slider starts at MIN_STEPS (for 2- and 3-step distilled LoRAs); its top stays 16, SDXL 30, extended 50
        fun stepCap(id: String?) = (if (Advanced.on) 50 else if (id == "sdxl") 30 else 16) - MIN_STEPS
        val stepsTv = text("")
        val stepsSb = SeekBar(this).apply { max = stepCap(prefs.getString("model", "")); progress = (prefs.getInt("steps", if (prefs.getString("model", "") in setOf("klein", "klein9")) 4 else 8) - MIN_STEPS).coerceIn(0, max)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT); thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT) }
        fun steps() = stepsSb.progress + MIN_STEPS
        var warmHook: (() -> Unit)? = null     // Anima's modulations computed ahead (AnimaGen.warmMods): set below, once the model is known
        fun stepLabel() { stepsTv.text = tr(R.string.steps, steps()); stepsUi = steps() }
        stepsSb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) = stepLabel()
            override fun onStartTrackingTouch(b: SeekBar?) {}
            override fun onStopTrackingTouch(b: SeekBar?) {
                prefs.edit().putInt("steps", steps()).putInt(stepsKey(loraModel), steps()).apply()   // 第 9 项：每模型步数记忆
                warmHook?.invoke()
            } }); stepLabel()
        val seedEt = EditText(this).apply { hint = tr(R.string.seed); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine() }
        // seed: the box as always (a number is used, empty = a new random seed every picture). "Fixed" puts the last picture's
        // seed in the box and lights up while the box holds one; pressed again it empties the box (random again).
        lateinit var seedBtn: Button
        fun seedLook() { val on = seedEt.text.isNotEmpty(); styled(seedBtn, if (on) ACCENT else FIELD, if (on) Look.onAccent else INK) }
        seedBtn = button(tr(R.string.fixed)) {
            if (seedEt.text.isNotEmpty()) seedEt.setText("") else lastSeed?.let { seedEt.setText(it.toString()) }
            seedLook() }
        // the box is kept (seed_box): the main screen is rebuilt after a model change, a conversion, settings -- a fixed seed stayed
        // fixed only until then and the next picture got a random one
        prefs.getString("seed_box", "")?.takeIf { it.isNotEmpty() }?.let { seedEt.setText(it) }
        seedEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { prefs.edit().putString("seed_box", e?.toString() ?: "").apply(); seedLook() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {} })
        seedLook()
        // as wide as the widest size from the start: a width that changed with the numbers while the slider moved could wrap the
        // label beside it onto a second line and back, and the screen under it jumped
        val sizeTv = note("").apply { gravity = Gravity.END; minWidth = paint.measureText("4096×4096").toInt() + paddingLeft + paddingRight + 2 }
        // the size under the ratio: two sliders, the width and the height (64 .. 4096 in 64s), the ratio free; the area is kept under the
        // model's largest (sizeCap: 2048x2048, Krea 1024x1024) by taking the other side down when one goes up. A ratio chip fills both
        // with its preset. Every picture model's size can be changed (Anima's RoPE table is computed, SDXL goes through sdxlFit);
        // they are hidden only for YuE2 (sizeScalable)
        fun sizeBar() = SeekBar(this).apply { max = (4096 - 256) / 64; isFocusable = false
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT); thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT) }
        val sizeSb = sizeBar(); val sizeSbH = sizeBar()
        var sizeMoved: (() -> Unit)? = null
        var sizeModel = "krea"      // the model whose cap the sliders keep to (set by refresh)
        // the ratio kept (the default): one slider over the sizes of that ratio (SizeLock); off: the width and the height apart. The
        // kept ratio is the one of the preset tapped last, or of the size on screen when the switch was turned on
        var locked = prefs.getBoolean("lock_ratio", true)
        var lockR = prefs.getFloat("lock_r", 0f).toDouble()
        var ratioNow: () -> Int = { 0 }
        var steps64: List<Pair<Int, Int>> = emptyList()
        fun keepRatio(w: Int, h: Int) { lockR = w.toDouble() / h; prefs.edit().putFloat("lock_r", lockR.toFloat()).apply() }
        fun syncSizeBars(skip: SeekBar? = null) {
            val custom = ratioNow() >= RATIOS.size
            val (w, h) = curSize(sizeModel, ratioNow())
            if (locked && !custom) {
                if (lockR <= 0) keepRatio(w, h)
                val preset = sizeOf(sizeModel, ratioNow())
                steps64 = SizeLock.sizes(lockR, sizeCap(sizeModel), preset.takeIf { Math.abs(it.first.toDouble() / it.second / lockR - 1) < 0.001 },
                    if (sizeModel == "sdxl") { s -> sdxlFit(s) == s } else { _ -> true })
                if (sizeSb !== skip) { sizeSb.max = maxOf(0, steps64.size - 1); sizeSb.progress = SizeLock.nearest(steps64, w to h) }
            } else {
                if (sizeSb !== skip) { sizeSb.max = (2048 - 256) / 64; sizeSb.progress = ((w - 256) / 64).coerceIn(0, sizeSb.max) }
                if (sizeSbH !== skip) { sizeSbH.max = (2048 - 256) / 64; sizeSbH.progress = ((h - 256) / 64).coerceIn(0, sizeSbH.max) }
            }
        }
        /** 拖动中的轻量更新：只改尺寸标签，不跑全量 refresh（全量里的 setText/visibility 会引起滚动跳动） */
        fun sizeLabel() {
            val (w, h) = curSize(sizeModel, ratioNow())
            val t = if (sizeModel == "yue") tr(R.string.a_song_style_above_lyrics_below) else "$w×$h"
            if (sizeTv.text.toString() != t) sizeTv.text = t
        }
        fun sizeMoved2(widthMoved: Boolean, v: Int, dragging: SeekBar?) {
            // 自定义模式（比例选「自定义」）或自由比例：两个滑块互不绑定，各自 256..2048 的 64 倍数
            val custom = ratioNow() >= RATIOS.size
            if (!locked || custom) {
                if (widthMoved) sizeW = (256 + v * 64).coerceIn(256, 2048)
                else sizeH = (256 + v * 64).coerceIn(256, 2048)
                sizeW = (sizeW / 64 * 64).coerceIn(256, 2048); sizeH = (sizeH / 64 * 64).coerceIn(256, 2048)
                syncSizeBars(dragging); sizeLabel(); return
            }
            val cap = sizeCap(sizeModel); val cur = curSize(sizeModel, 0)
            var w = cur.first; var h = cur.second
            if (widthMoved) { w = 256 + v * 64; if (w.toDouble() * h > cap) h = ((cap / w) / 64).toInt() * 64 }
            else { h = 256 + v * 64; if (w.toDouble() * h > cap) w = ((cap / h) / 64).toInt() * 64 }
            sizeW = w.coerceAtLeast(256); sizeH = h.coerceAtLeast(256)
            syncSizeBars(dragging); sizeLabel()
        }
        for ((sb, isW) in listOf(sizeSb to true, sizeSbH to false)) sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if (!u) return
                if (!locked) sizeMoved2(isW, v, b)
                else steps64.getOrNull(v)?.let { if (it.first != sizeW || it.second != sizeH) { sizeW = it.first; sizeH = it.second; sizeLabel() } } }
            override fun onStartTrackingTouch(b: SeekBar?) {}
            override fun onStopTrackingTouch(b: SeekBar?) {
                prefs.edit().putInt("size_w", sizeW).putInt("size_h", sizeH).apply()
                saveSizeMem(loraModel, prefs.getString("ratio_name", "2:3") ?: "2:3", sizeW, sizeH)   // 第 9 项：每模型尺寸记忆
            } })
        // the models on this phone, always shown: with one it simply says which model draws
        val installed = (models.installed(chip!!).filter { it.isModel } + listOfNotNull(Models.Pack("yue", "YuE2", true, emptyList()).takeIf { Yue.present(models.root) && models.installed(chip!!).none { p -> p.id == "yue" } },
            Models.Pack("moss", "MOSS-Image Turbo", true, emptyList()).takeIf { MossGen.present(models.root) && models.installed(chip!!).none { p -> p.id == "moss" } },
            Models.Pack("klein", "FLUX.2 Klein 4B", true, emptyList()).takeIf { KleinGen.present(models.root) && models.installed(chip!!).none { p -> p.id == "klein" } },
            Models.Pack("klein9", "FLUX.2 Klein 9B", true, emptyList()).takeIf { KleinGen.present(models.root, "klein9_bundle") && models.installed(chip!!).none { p -> p.id == "klein9" } },
            Models.Pack("zimage", "Z-Image Turbo", true, emptyList()).takeIf { ZImageGen.present(models.root) && ZImageGen.chipOk(chip) && models.installed(chip!!).none { p -> p.id == "zimage" } },
            Models.Pack("sdxl", "SDXL 1.0", true, emptyList()).takeIf { SdxlGen.present(models.root) && models.installed(chip!!).none { p -> p.id == "sdxl" } },
            Models.Pack("mage", "Mage-Flow Edit-Turbo", true, emptyList()).takeIf { MageGen.present(models.root) }))
            .ifEmpty { if (uiPreview || noModels) models.offered().filter { it.isModel }.ifEmpty { listOf(Models.Pack("krea", "Krea 2 Turbo", true, emptyList()), Models.Pack("anima", "Anima Turbo", true, emptyList())) }
                       else emptyList() }
        // the saved model when it can draw, else the first that can (a pack kept without its built-in model and no fine-tune cannot)
        var modelId = installed.firstOrNull { it.id == prefs.getString("model", "") && usable(it) }?.id ?: installed.firstOrNull { usable(it) }?.id ?: installed.first().id
        // the prompt box holds a song's style for YuE2 and the picture's prompt for the image models: each kept apart, swapped as the model changes
        var textKey = promptKey(modelId)
        promptEt.setText(prefs.getString(textKey, ""))
        // kept as it is typed: an edit made while pictures were being made was lost when the screen was built again at the end
        // (the box was filled from what the last press had saved). Loading the other model's text writes back the same text
        promptEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { prefs.edit().putString(textKey, e.toString()).apply() }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {} })
        lyricsEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { prefs.edit().putString("lyrics", e.toString()).apply() }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {} })
        // the first run, before any step count was chosen: the opened model's own usual one (the slider above was made before the model was known)
        stepsSb.max = stepCap(modelId)
        val savedStep = prefs.getInt(stepsKey(modelId), 0)
        if (savedStep > 0) stepsSb.progress = (savedStep - MIN_STEPS).coerceIn(0, stepsSb.max)
        else if (!prefs.contains("steps")) stepsSb.progress = (usualSteps(modelId) - MIN_STEPS).coerceIn(0, stepsSb.max)
        // a second later (the steps of a newly chosen model are set by then), not while a picture is being made
        val warmRun = Runnable { if (modelId == "anima" && !running) AnimaGen.warmMods(models.root, steps(), Advanced.tuning("anima")) { Logs.add(it) } }
        warmHook = { stepsSb.removeCallbacks(warmRun); stepsSb.postDelayed(warmRun, 1000) }
        // 第 9/11 项：比例/尺寸按模型记忆；MOSS 没有记忆时用它的默认 1:1 1024×1024
        var ratioIdx = RATIOS.indexOfFirst { it.first == prefs.getString("ratio_name", "2:3") }.coerceAtLeast(0)
        val mem0 = readSizeMem(modelId)
        if (mem0 != null) {
            val rn = mem0.optString("ratio", "")
            ratioIdx = RATIOS.indexOfFirst { it.first == rn }.let { if (it < 0) RATIOS.size else it }
            sizeW = mem0.optInt("w", sizeW); sizeH = mem0.optInt("h", sizeH)
        } else if (modelId == "moss") {
            ratioIdx = RATIOS.indexOfFirst { it.first == "1:1" }.coerceAtLeast(0)
            val p = sizeOf("moss", ratioIdx); sizeW = p.first; sizeH = p.second
        }
        // the size and the prompt limit both depend on the model as well as the ratio
        var audioMode: ((Boolean) -> Unit)? = null      // YuE2: the image controls hidden (set once they exist, below)
        fun refresh() {
            audioMode?.invoke(modelId == "yue")
            sizeModel = modelId
            if (sizeScalable(modelId) && (sizeW <= 0 || sizeH <= 0)) { val p = sizeOf(modelId, if (ratioIdx < RATIOS.size) ratioIdx else 0); sizeW = p.first; sizeH = p.second }
            val (w, h) = curSize(modelId, ratioIdx)
            sizeSb.visibility = if (sizeScalable(modelId)) View.VISIBLE else View.GONE; sizeSbH.visibility = if (locked) View.GONE else sizeSb.visibility
            if (sizeScalable(modelId)) syncSizeBars()
            val sizeText = if (modelId == "yue") tr(R.string.a_song_style_above_lyrics_below)
                else "$w×$h"
            if (sizeTv.text.toString() != sizeText) sizeTv.text = sizeText   // 不变就不重排（hex.40 行为：切宽高比立即更新）
            limit = when (modelId) {   // the prompt's length limit, in characters
                "anima" -> AnimaGen.CTX - 12
                "yue" -> 3000
                "sdxl" -> 300
                "mage" -> MageGen.BODY
                // the others' rows grow with the text: no length of their own, only what the chip's attention takes beside the picture
                else -> KreaGen.textCap(w, h)
            }
            count()
            lyricsBox.visibility = if (modelId == "yue") View.VISIBLE else View.GONE
            songTitleBox.visibility = lyricsBox.visibility
            negBox?.visibility = if (modelId == "yue" || modelId == "mage") View.GONE else View.VISIBLE
            promptEt.hint = if (modelId == "yue") tr(R.string.style_tags_e_g_pop_female)
                else tr(if (modelId == "mage") R.string.tool_what_edit else R.string.describe_the_picture_in_english)
            // the free memory (and the battery's temperature) for every model now: it says why a run may be slow, and that the app watches it
            if (this::memTv.isInitialized) memTv.visibility = if (modelId == "yue") View.GONE else View.VISIBLE
            val changed = loraModel != modelId
            promptKey(modelId).let { want -> if (want != textKey) {
                prefs.edit().putString(textKey, promptEt.text.toString()).apply(); textKey = want
                promptEt.setText(prefs.getString(want, "")); updateTrBtn() } }
            loraModel = modelId; Advanced.kind = Advanced.kindOf(modelId); loraLabel()
            buttons()
            if (changed) { negEt?.let { e -> val n = Advanced.negative; if (e.text.toString() != n) e.setText(n) }; foldRefresh["neg"]?.invoke(); extRefill?.invoke() }
            // MOSS-Image's tokenizer read from the moment it is chosen (seconds of parsing otherwise at the first picture)
            if (changed && modelId == "moss") MossText.warm(File(models.root, "moss_bundle/tok"))
            if (changed) warmHook?.invoke()
        }
        var setRatioChip: ((Int) -> Unit)? = null
        val (ratioRow, ratioAt) = chips(RATIOS.map { it.first } + tr(R.string.size_custom), ratioIdx, textSp = 10f, onSet = { setRatioChip = it }) { it ->
            ratioIdx = it
            if (sizeScalable(modelId) && it < RATIOS.size) { val p = sizeOf(modelId, it); sizeW = p.first; sizeH = p.second; prefs.edit().putInt("size_w", sizeW).putInt("size_h", sizeH).apply(); keepRatio(p.first, p.second) }
            else if (!sizeScalable(modelId)) { }
            val rn = if (it in RATIOS.indices) RATIOS[it].first else "custom"
            prefs.edit().putString("ratio_name", rn).apply(); saveSizeMem(modelId, rn, sizeW, sizeH)
            refresh() }
        ratioNow = { ratioIdx }
        sizeMoved = { sizeLabel() }   // 拖动中只需更新标签；比例切换走 refresh()
        val lockSw = toggle(tr(R.string.opt_lock_ratio), locked) { want ->
            locked = want; prefs.edit().putBoolean("lock_ratio", want).apply()
            if (want) { val (w, h) = curSize(sizeModel, ratioIdx); keepRatio(w, h) }
            refresh(); want
        }.view
        // 提示词比例识别：分辨率和（长宽相加）+ 开关。开关关着时完全不参与（原有逻辑原样）
        val sumTv = note("").apply { width = px(120); gravity = Gravity.END }
        val sumSb = SeekBar(this).apply {
            max = (PromptRatio.SUM_MAX - PromptRatio.SUM_MIN) / 64; isFocusable = false
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT); thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progress = ((promptRatioSum() - PromptRatio.SUM_MIN) / 64).coerceIn(0, max)
        }
        // 标题带说明：「分辨率和(提示词无比例时不生效)」，与数值同行
        val sumLabel = note(tr(R.string.resolution_sum), 13f)
        val sumRow = line(sumLabel, sumTv)
        fun promptSumLabel() {
            val v = PromptRatio.SUM_MIN + sumSb.progress * 64
            sumTv.text = "$v"
            prefs.edit().putInt("prompt_ratio_sum", v).apply()
        }
        // 开关关着时隐藏整行（标题+说明+数值）与滑块，打开才显示
        fun ratioSumVisible(show: Boolean) {
            sumRow.visibility = if (show) View.VISIBLE else View.GONE
            sumSb.visibility = if (show) View.VISIBLE else View.GONE
        }
        val ratioSw = toggle(tr(R.string.prompt_ratio_recognition), promptRatioOn()) { want ->
            prefs.edit().putBoolean("prompt_ratio_on", want).apply()
            ratioSumVisible(want); promptSumLabel(); want
        }.view
        sumSb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if (!u) return; promptSumLabel() }
            override fun onStartTrackingTouch(b: SeekBar?) {}
            override fun onStopTrackingTouch(b: SeekBar?) {} })
        promptSumLabel()
        ratioSumVisible(promptRatioOn())
        syncSizeBars(); refresh()
        // the model: one button, the model and its version ("Krea 2 · Turbo"); a tap picks the model, then the version when it has
        // more than one. In extended mode a fine-tune brought in is one of the versions, and named in place of the built-in one.
        var modelIdx = installed.indexOfFirst { it.id == modelId }.coerceAtLeast(0)
        val modelBtn = button("") {}
        fun modelLabel() { val m = installed[modelIdx]
            val ci = if (m.id != "yue") Custom.list(models.root, m.id).firstOrNull { it.name == Advanced.custom(m.id) } else null
            // a fine-tune in extended mode (or with no built-in model); the INT8 copy in any mode, shown as the version at INT8
            val c = when { ci == null -> ""; ci.i8copy -> "${versionOf(m)}  ·  INT8"; Advanced.on || !models.hasBase(m.id) -> ci.name; else -> "" }
            val v = c.ifEmpty { versionOf(m) }; modelBtn.text = if (v.isEmpty()) familyOf(m) else familyOf(m) + "  ·  " + v }
        // a model picked: on the button, or named by a local API request (LocalApi)
        fun pickModel(i: Int, custom: String) {
            if (running) return
            val oldKind = Advanced.kindOf(modelId)
            val keepSteps = steps()
            val oldStepsKey = stepsKey(modelId)
            // 第 9 项：先记住旧模型的比例/尺寸，切走后由新模型恢复自己的记忆
            saveSizeMem(modelId, if (ratioIdx in RATIOS.indices) RATIOS[ratioIdx].first else "custom", sizeW, sizeH)
            val sameKind = Advanced.kindOf(installed[i].id) == oldKind
                val laid = (modelId == "mage") != (installed[i].id == "mage")      // Mage-Flow's screen starts with its pictures: laid out anew
                modelIdx = i; modelId = installed[i].id
                // outside the extended mode only the INT8 copy is a choice: picking the built-in one leaves an extended-mode fine-tune chosen
                val i8 = { n: String -> Custom.list(models.root, modelId).any { it.name == n && it.i8copy } }
                if (Advanced.on || !models.hasBase(modelId) || i8(custom) || custom.isEmpty() && i8(Advanced.custom(modelId))) Advanced.setCustom(modelId, custom)
                prefs.edit().putString("model", modelId).apply()       // kept, so a redraw (the Wan buttons, settings) stays on it
                // the sampling settings are kept per model and per fine-tune: the defaults and the open panel follow the one just picked
                Advanced.kind = Advanced.kindOf(modelId)
                val usual = usualSteps(modelId)
                stepsSb.max = stepCap(modelId)
                // 第 9 项：每模型步数留存——切走前记住旧值，切回时恢复；没记忆才用常规默认（同家族沿用当前值）
                prefs.edit().putInt(oldStepsKey, keepSteps).apply()
                val newKey = stepsKey(modelId)
                val savedSteps = prefs.getInt(newKey, 0)
                val useSteps = if (savedSteps > 0) savedSteps else if (sameKind) keepSteps else usual
                stepsSb.progress = (useSteps - MIN_STEPS).coerceIn(0, stepsSb.max)
                prefs.edit().putInt("steps", stepsSb.progress + MIN_STEPS).putInt(newKey, stepsSb.progress + MIN_STEPS).apply()
                stepsUi = stepsSb.progress + MIN_STEPS
                // 第 9/11 项：恢复新模型的比例/尺寸记忆；MOSS 没记忆时默认 1:1 1024×1024
                val mem = readSizeMem(modelId)
                if (mem != null) {
                    val rn = mem.optString("ratio", "2:3")
                    ratioIdx = RATIOS.indexOfFirst { it.first == rn }.let { if (it < 0) RATIOS.size else it }
                    sizeW = mem.optInt("w", sizeW); sizeH = mem.optInt("h", sizeH)
                } else if (modelId == "moss") {
                    ratioIdx = RATIOS.indexOfFirst { it.first == "1:1" }.coerceAtLeast(0)
                    val p = sizeOf("moss", ratioIdx); sizeW = p.first; sizeH = p.second
                } else {
                    ratioIdx = RATIOS.indexOfFirst { it.first == prefs.getString("ratio_name", "2:3") }.coerceAtLeast(0)
                    sizeW = prefs.getInt("size_w", 0); sizeH = prefs.getInt("size_h", 0)
                }
                prefs.edit().putString("ratio_name", if (ratioIdx in RATIOS.indices) RATIOS[ratioIdx].first else "custom")
                    .putInt("size_w", sizeW).putInt("size_h", sizeH).apply()
                if (ratioIdx in RATIOS.indices) sizeOf(modelId, ratioIdx).let { keepRatio(it.first, it.second) }
                setRatioChip?.invoke(ratioIdx)
                mossStepLoraOnSwitch(modelId)   // 切到 MOSS 且挂着 step 加速 LoRA：采样器/调度器切 euler/normal
                modelLabel(); refresh(); extRefill?.invoke()
                if (laid) route()
        }
        modelBtn.setOnClickListener {
            if (running) return@setOnClickListener
            modelPicker(installed) { i, custom -> pickModel(i, custom) }
        }
        modelLabel()
        // in extended mode a + beside it: bringing fine-tunes in (and deleting them, in the same panel). A + and not a gear: the
        // gear is Settings at the top now, and two gears read as one thing
        val modelRow = if (!Advanced.on || modelId == "mage") modelBtn else line(modelBtn, styled(Button(this), FIELD, INK).apply {
            text = "+"; textSize = 24f; contentDescription = tr(R.string.bring_in_a_model); minWidth = px(50); minimumWidth = px(50); setPadding(0, 0, 0, 0)
            setOnClickListener { if (!running) modelSettings() } })
        val modelAt = { modelIdx }
        refresh()
        // how many pictures one press makes: a stepper with the number in words, not a bare box
        var count = prefs.getInt("count", 1).coerceIn(1, 99)
        // how many pictures one press makes, typed in (1-99); beside it the presets (everything on screen in one)
        val countEt = field(EditText(this).apply { setText("$count"); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(); gravity = Gravity.CENTER
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { count = e.toString().toIntOrNull()?.coerceIn(1, 99) ?: 1; prefs.edit().putInt("count", count).apply() }
            }) })
        val countLabel = note(tr(R.string.pictures), 14f)
        val countRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(countLabel)
            addView(countEt, LinearLayout.LayoutParams(px(70), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
            addView(button(tr(R.string.presets)) { if (!running) presets(promptEt) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(10) }) }
        // a Kroma picture's settings back on the screen (also at the foot of the presets)
        // a few seeds' compositions first, the one liked then drawn whole (Scout); in extended mode, not for SDXL (no live preview)
        var wantScout = false
        val scoutBtn = button(tr(R.string.scout_btn, Scout.COUNT)) { if (!running && graph == null) { wantScout = true; try { goBtn.performClick() } finally { wantScout = false } } }
        val fromPicture = button(tr(R.string.read_from_a_picture)) { if (!running) pickPictureSettings() }
        heatOneLine = false; statusTv = text("", 13f).apply { maxLines = 5; ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE
            // an empty status takes no room: idle, the temperatures sit right over Generate instead of a blank line apart
            addTextChangedListener(object : android.text.TextWatcher { override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { visibility = if (e.isNullOrBlank()) View.GONE else View.VISIBLE } }) }   // in the foot bar: a long error does not push the screen away          // no time estimate before a run: it differed by phone and heat, and read as a promise
        bar = DockBar(this).apply { progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(FIELD); visibility = View.INVISIBLE
            // the moving line while preparing (no step yet) stays the platform's teal it always had (the theme's accent turned it orange):
            // it tells "getting ready" apart from the steps' orange
            indeterminateTintList = android.content.res.ColorStateList.valueOf(if (Look.light) Color.rgb(0x00, 0x96, 0x88) else Color.rgb(0x80, 0xCB, 0xC4)) }
        grid = BlockGrid(this, ACCENT, FIELD).apply { visibility = View.GONE; setPadding(0, px(6), 0, px(6)) }
        // beside the status, one line: there the status was narrower and its time came and went onto a second line, so the picture below jumped.
        // Now the temperatures are smaller and the running status shrinks to fit one line (heatLine) instead of wrapping
        tempTv = note("", 11f).apply { gravity = Gravity.END; setSingleLine(); visibility = if (Advanced.on && Advanced.showHeat) View.VISIBLE else View.GONE; text = if (Advanced.on && Advanced.showHeat) heat() else "" }
        ticker.removeCallbacks(tick); ticker.post(tick)
        lockTv = note(tr(R.string.much_slower_if_the_screen)).apply { visibility = View.GONE }
        askTv = note(tr(R.string.sending_the_log_helps_even)).apply {
            visibility = View.GONE; setTextColor(ACCENT); setOnClickListener { visibility = View.GONE; bugReport() } }
        img = ImageView(this).apply { adjustViewBounds = true }
        val songBox = songPanel()
        reportTv = note(tr(R.string.report_this_picture), 12f).apply { visibility = View.GONE; paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG; setOnClickListener { reportPicture() } }
        goBtn = primary(tr(R.string.generate)) {
            picDotOff()
            if (!running && graph != null) { runGraph(); return@primary }
            if (running) { scout?.quit = true; stopRequested = true
                // at once: chosen (the default, and always outside the extended mode), or still preparing (no step yet: the text, the
                // modulations, the engine opening), or a step that would end under half way (a stop there saves nothing, so finishing it is waiting for nothing)
                val blk = !Advanced.on || Advanced.stopBlock || stepNow < 0 || (stepNow + 1) * 2 < stepsNow; if (blk) Engine.abort(true)
                status(if (blk) tr(R.string.stopping_after_this_block) else tr(R.string.stopping_at_the_end_of_this))
                return@primary }
            val model = installed[modelAt().coerceIn(0, installed.size - 1)]
            if (noModels) { status(tr(R.string.no_model_on_this_phone_yet_2)); return@primary }
            if (onlyEdits(model.id) && imgRefs().isEmpty()) { status(tr(R.string.edit_needs_picture)); return@primary }
            if (!usable(model)) { status(tr(R.string.no_model_to_draw_with_bring)); return@primary }       // VAE and encoders only, and no fine-tune
            val styleRaw = promptEt.text.toString().trim(); val lyrics = lyricsEt.text.toString().trim()
            val style = expandPromptFor(model.id, styleRaw)
            // YuE2 reads one text: the style, then the lyrics from their first [section] (Yue.split); lyrics without one get [Verse].
            // No lyrics: a song with no words, given as a section holding a comma (what people typed to get one; it runs, and makeSong
            // caps such a song at 2 minutes since the model rarely ends it)
            val prompt = if (mageEdits(model.id) && imgRefs().isNotEmpty()) style       // an instruction: the model's fixed prompt is not part of it
                         else if (model.id != "yue") style
                         else if (style.isEmpty() && lyrics.isEmpty()) "" else style + "\n" + (if (lyrics.isEmpty()) "[Verse]\n," else if (lyrics.startsWith("[")) lyrics else "[Verse]\n$lyrics")
            if (prompt.isEmpty()) { status(if (model.id == "yue") tr(R.string.write_the_style_or_the_lyrics) else tr(R.string.write_a_prompt_first)); return@primary }
            Safety.refuse(prompt, modelId, showsAdult())?.let { Logs.add("prompt refused by the filter (adult on)"); status(it); return@primary }
            if (model.id !in setOf("krea", "anima", "moss", "klein", "klein9", "zimage", "sdxl", "mage", "yue")) { status(tr(R.string.is_not_runnable_in_this, model.name)); return@primary }
            val ratioName = if (ratioAt() in RATIOS.indices) RATIOS[ratioAt()].first else "custom"
            prefs.edit().putString(promptKey(model.id), styleRaw).putString("lyrics", lyrics).putInt("steps", steps()).putString("ratio_name", ratioName).putString("model", model.id).apply()
            prefs.edit().putInt(stepsKey(model.id), steps()).apply(); saveSizeMem(model.id, ratioName, sizeW, sizeH)
            var (w, h) = curSize(model.id, ratioAt())
            // 提示词里的比例（原文，不含关键词展开）：识别开着时按它算这次的宽高，不写回保存的比例设置
            promptRatioSize(model.id, styleRaw, null)?.let { p ->
                w = p.first; h = p.second
                Logs.add("prompt ratio: ${p.first}x${p.second} (from the prompt)")
            }
            if (model.id == "anima" && !AnimaGen.accepts(File(models.root, "anima_bundle"), w, h)) { status(tr(R.string.ratio_not_available, model.name)); return@primary }
            val seed0 = seedEt.text.toString().toLongOrNull()
            if (wantScout) { startScout(Job(prompt, steps(), seed0, w, h, model.id, loraList(model.id))); return@primary }
            generate(List(count) { Job(prompt, steps(), seed0?.plus(it), w, h, model.id, loraList(model.id), raw = styleRaw) })
        }
        // a picture asked for over the local API (LocalApi): the model, LoRAs and steps on this screen, the request's prompt, size
        // (fitted to the model as the size sliders are) and seed; null when it started, else why not
        apiModel = { installed.getOrNull(modelAt().coerceIn(0, (installed.size - 1).coerceAtLeast(0)))?.name ?: "Metheus" }
        apiProps = { val m = installed.getOrNull(modelAt().coerceIn(0, (installed.size - 1).coerceAtLeast(0)))
            org.json.JSONObject().put("model", m?.id ?: "").put("steps", steps()).also { o ->
                m?.let { runCatching { curSize(it.id, ratioAt()) }.getOrNull() }?.let { (w, h) -> o.put("width", w).put("height", h) } } }
        apiGo = go@{ r ->
            if (running) return@go "busy: another generation is running"
            if (noModels || installed.isEmpty()) return@go "no model on this phone yet"
            if (r.model.isNotEmpty()) { val i = installed.indexOfFirst { it.id == r.model }
                if (i < 0) return@go "model not on this phone: ${r.model}"
                if (i != modelIdx) { Logs.add("local API: model ${r.model}"); pickModel(i, Advanced.custom(r.model)) } }
            val model = installed[modelAt().coerceIn(0, installed.size - 1)]
            if (model.id !in setOf("krea", "anima", "moss", "klein", "klein9", "zimage", "sdxl") || !draws(model))
                return@go "the model on Metheus's screen (${model.name}) does not draw pictures: choose a picture model there"
            val apiPrompt = r.prompt
            Safety.refuse(apiPrompt, model.id)?.let { Logs.add("API prompt refused by the filter"); return@go it }
            val (w, h) = when {
                r.w <= 0 || r.h <= 0 -> curSize(model.id, ratioAt())
                model.id == "anima" -> sizeOf(model.id, RATIOS.indices.minByOrNull { i -> Math.abs(Math.log(RATIOS[i].second.toDouble() / RATIOS[i].third * r.h / r.w)) } ?: 0)
                else -> fitArea(r.w, r.h, sizeCap(model.id)).let { if (model.id == "sdxl") sdxlFit(it) else it } }
            if (model.id == "anima" && !AnimaGen.accepts(File(models.root, "anima_bundle"), w, h)) return@go "this size is not available for ${model.name}"
            Logs.add("local API request: ${model.id} ${w}x$h")
            val n = if (r.steps > 0) r.steps.coerceIn(MIN_STEPS, stepsSb.max + MIN_STEPS) else steps()
            val loras = r.loras?.also { l -> l.firstOrNull { !File(loraRoot(model.id), it.first).isDirectory }?.let { return@go "LoRA not found for ${model.id}: ${it.first}" } }
                ?: loraList(model.id)
            generate(listOf(Job(apiPrompt, n, r.seed, w, h, model.id, loras)))
            if (!running) "could not start" else null
        }
        // held: "save as", a file anywhere the user picks
        saveBtn = button(tr(R.string.save)) { saveShown() }.apply { setOnLongClickListener { saveShownAs(); true } }
        // more pictures than one: the arrows page through this session's pictures (swiping the picture does the same)
        pagerTv = note("", 13f).apply { gravity = Gravity.CENTER }
        pager = row(button("‹") { showShot(shotAt - 1) }, pagerTv, button("›") { showShot(shotAt + 1) }).apply { visibility = View.GONE }
        img.setOnTouchListener(object : View.OnTouchListener {
            var x0 = 0f
            override fun onTouch(v: View, e: android.view.MotionEvent): Boolean {
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> x0 = e.x
                    android.view.MotionEvent.ACTION_UP -> { val dx = e.x - x0; if (Math.abs(dx) > px(36)) showShot(shotAt + if (dx < 0) 1 else -1) else v.performClick() }
                }
                return true
            }
        })
        // 主页预览并入历史单张预览：同一套放大与操作。以历史孪生文件为准（没有才用会话缓存），
        // 这样预览里删除/收藏会走 History.delete → 自动同步删掉主页这份缓存并刷新会话图
        img.setOnClickListener { lastFile?.takeIf { f -> f.isFile }?.let { f ->
            openHistoryFile(historyTwinOf(f) ?: f, { refresh() }, History.list(this))
        } }
        loraBtn = button("") { if (!running) loraDialog(promptEt) }; loraLabel()
        // Krea 2 / Anima: a start picture (img2img) and how much of it is redrawn: the steps before that are skipped, the picture noised to where they end
        imgStartBtn = button(startLabel()) {
            if (running) return@button
            if (noStart() && !canEdit(loraModel)) { offerEdit { route() }; return@button }      // its picture is for an edit: the edit model first
            // Klein: the button adds references until there are three (each one goes with its own ✕); img2img: one start picture, a tap clears it
            if (editMode() && imgRefs().size >= 3) { status(tr(R.string.up_to_3_references_remove_one)); return@button }
            pickPictures(if (editMode()) refSlots().count { !it.isFile } else if (noStart()) 3 else 1, PICK_IMG_START)
        }
        // Krea 2 and Klein: the start pictures as img2img's one picture or as references to edit; going back to img2img keeps the first
        startModeRow = chips(listOf("img2img", tr(R.string.start_mode_edit)), if (editMode()) 1 else 0, quiet = true) {
            if (running) return@chips
            if (it == 1 && !canEdit(loraModel)) { val m = loraModel; route(); offerEdit { prefs.edit().putString("start_mode_$m", "edit").apply(); route() }; return@chips }
            prefs.edit().putString("start_mode_$loraModel", if (it == 1) "edit" else "img2img").apply()
            if (it == 0) { File(cacheDir, "img_ref2.img").delete(); File(cacheDir, "img_ref3.img").delete() }
            Logs.add("start mode $loraModel: ${if (it == 1) "edit" else "img2img"}"); route() }.first
        keepRow = chips(listOf(tr(R.string.edit_whole), tr(R.string.edit_changed_only)), if (prefs.getBoolean("edit_keep", false)) 1 else 0, quiet = true) {
            if (!running) { prefs.edit().putBoolean("edit_keep", it == 1).apply(); Logs.add("edit keep ${it == 1}") } }.first
        startThumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(4), 0, px(4)); visibility = View.GONE }
        keepRow = chips(listOf(tr(R.string.edit_whole), tr(R.string.edit_changed_only)), if (prefs.getBoolean("edit_keep", false)) 1 else 0, quiet = true) {
            if (!running) { prefs.edit().putBoolean("edit_keep", it == 1).apply(); Logs.add("edit keep ${it == 1}") } }.first
        maskBtn = button(if (imgMask().isFile) tr(R.string.mask_painted)
                         else tr(R.string.mask_none_the_whole_picture)) {
            if (!running) maskDialog() }
        fitBtn = chips(listOf(tr(R.string.mode_in), tr(R.string.mode_out)), if (imgFit()) 1 else 0, quiet = true) {
            if (!running) { prefs.edit().putBoolean("img_fit", it == 1).apply(); route() } }.first
        val strengths = listOf(30, 45, 60, 75, 90).let { if (denoisePct() in it) it else (it + denoisePct()).sorted() }     // a read-back or older value stays on the list
        denoiseBtn = dropdown(tr(R.string.change_title), strengths.map { strengthOf(it) }, strengths.indexOf(denoisePct())) {
            if (!running) { prefs.edit().putInt("denoise", strengths[it]).apply(); route() } }.first
        refBoxV = refBox()
        // YuE2: the song's length as chips. "Auto": the model ends the song where its lyrics and score do (nudged only from about
        // three and a half minutes on, so a song it never ends cannot run the phone out of memory); a length: the model is nudged
        // to end near it (the model's soft end), cut with a fade only at 130% of it
        val lens = listOf(0, 30, 60, 120, 180, 240)
        val (lenRow, _) = chips(listOf(tr(R.string.auto_2), tr(R.string.t_30_s), tr(R.string.t_1_min),
            tr(R.string.t_2_min), tr(R.string.t_3_min), tr(R.string.t_4_min)),
            lens.indexOf(yueSeconds()).coerceAtLeast(0), perRow = 3) { prefs.edit().putInt("yue_seconds", lens[it]).apply() }
        // YuE2: the sound's flow-matching steps (yue-synth's own default is 32; fewer is faster, the sound may be rougher)
        // a slider 4..32 (any count, not only the four presets it had), the count shown beside the title
        val ystepTv = note("", 13f)
        fun ystepLabel(n: Int) { ystepTv.text = tr(R.string.yue_steps_title) + "  ·  $n" }
        val stepRow = SeekBar(this).apply { max = 32 - 4; progress = (yueSteps() - 4).coerceIn(0, max)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT); thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { ystepLabel(v + 4); if (u) prefs.edit().putInt("yue_steps", v + 4).apply() }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {} }) }
        ystepLabel(stepRow.progress + 4)
        yueLenBtn = column(note(tr(R.string.length_of_an_instrumental_a_song)), lenRow, ystepTv, stepRow).apply { visibility = if (loraModel == "yue") View.VISIBLE else View.GONE }
        loraLabel()   // 所有按钮都建好后刷新一次（缩略图 / 编辑模式 chip / 可见性）
        // Anima keeps as many of its parts loaded as the phone has memory for: the line says how much there is, and a tap
        // asks the system to drop other apps' background processes
        memTv = note("", 12f).apply { setOnClickListener { freeMemory() } }; showMemory()
        // YuE2 makes a song: the screen keeps the style, the lyrics, the length, the seed and how many; the steps, the ratio and
        // the picture's own buttons go (loraLabel hides LoRA and the start image for it)
        val ratioLine = line(note(tr(R.string.aspect_ratio)), sizeTv)
        val share = button(tr(R.string.share)) { shareLast() }
        val up = button(tr(R.string.upscale_2)) { upscale() }
        // 常驻放大：开启后每张生成的图自动放大，端口也只返回放大后的图
        val upAlways = button(if (prefs.getBoolean("upscale_always", false)) tr(R.string.upscale_always_on) else tr(R.string.upscale_always)) {
            prefs.edit().putBoolean("upscale_always", !prefs.getBoolean("upscale_always", false)).apply()
            route()
        }.apply {
            if (prefs.getBoolean("upscale_always", false)) { setTextColor(android.graphics.Color.WHITE); background = round(ACCENT, 14) }
        }
        // the picture on screen as the next run's start image (img2img) or, for Klein, its reference: no trip through the gallery picker
        val reuse = button(tr(R.string.use_as_start)) {
            val f = lastFile ?: return@button
            if (runCatching { f.copyTo(imgStart(), overwrite = true); File(cacheDir, "img_ref2.img").delete(); File(cacheDir, "img_ref3.img").delete(); imgMask().delete() }.isSuccess) {
                loraLabel(); status(if (editMode()) tr(R.string.this_picture_is_the_reference_now)
                                else tr(R.string.this_picture_is_the_start_image)) }
        }
        extraBtns = listOf(saveBtn, share, up, reuse); extraBtns.forEach { it.isEnabled = false }
        // 图片操作：两组分段按钮（与对话页顶部同款）。收藏/删除直接走历史相册（historyTwin 为准，自动双向同步）
        val (saveSeg, saveBtns) = chatSeg(listOf(tr(R.string.save), tr(R.string.history_fav), tr(R.string.share), tr(R.string.tr_delete_ok)),
            listOf(1f, 1f, 1f, 1f), 40)
        saveBtn = saveBtns[0]
        favSeg = saveBtns[1]
        saveBtns[0].setOnClickListener { saveShown() }
        saveBtns[1].setOnClickListener { favToggle() }
        saveBtns[2].setOnClickListener { shareLast() }
        saveBtns[3].setOnClickListener { delShown() }
        val (upSeg, upBtns) = chatSeg(listOf(tr(R.string.upscale_2), tr(R.string.upscale_always), tr(R.string.use_as_start)),
            listOf(1f, 1.15f, 1.15f), 40)
        upAlwaysSeg = upBtns[1]
        upBtns[0].setOnClickListener { upscale() }
        upBtns[1].setOnClickListener {
            val v = !prefs.getBoolean("upscale_always", false)
            prefs.edit().putBoolean("upscale_always", v).apply()
            upAlwaysSeg?.text = if (v) tr(R.string.upscale_always_on) else tr(R.string.upscale_always)
        }
        upAlwaysSeg?.text = if (prefs.getBoolean("upscale_always", false)) tr(R.string.upscale_always_on) else tr(R.string.upscale_always)
        upBtns[2].setOnClickListener {
            val f = lastFile ?: return@setOnClickListener
            if (runCatching { f.copyTo(imgStart(), overwrite = true); File(cacheDir, "img_ref2.img").delete(); File(cacheDir, "img_ref3.img").delete(); imgMask().delete() }.isSuccess) {
                loraLabel(); status(if (editMode()) tr(R.string.this_picture_is_the_reference_now)
                                else tr(R.string.this_picture_is_the_start_image)) }
        }
        val saveRow = saveSeg; val upRow = upSeg
        // 快捷分类：与历史相册同一套（AlbumClassify 写进历史文件的 meta，相册页直接可见）
        val catNames = listOf("未分类", "写实", "动漫", "3D", "NSFW")
        val catVals = listOf(AlbumClassify.NONE, AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D, AlbumClassify.NSFW)
        val (catDd, catSet) = dropdown(tr(R.string.album_category), catNames, 0) { i ->
            lastFile?.let { f -> val t = historyTwinOf(f) ?: f
                AlbumClassify.setCategory(t, catVals[i]); History.invalidate()
                status(if (catVals[i].isEmpty()) "已移至未分类" else "已归入「${AlbumClassify.label(catVals[i])}」") } }
        catPick = { val t = lastFile?.let { historyTwinOf(it) ?: it }
            val c = t?.let { AlbumClassify.category(it) } ?: ""
            catSet(catVals.indexOf(c).coerceAtLeast(0)); catDd.isEnabled = lastFile != null && !running; catDd.alpha = if (catDd.isEnabled) 1f else 0.5f
            dockCatBtn?.text = if (c.isNotEmpty()) AlbumClassify.label(c) else "未分类" }
        val albumRow = catDd
        // with no picture on screen (none made yet, or the last one deleted) these are hidden: an empty picture and greyed rows were left
        resultRows = listOf(albumRow, saveRow, upRow)
        // deletes the picture on screen (asked first, unless "don't ask again" was ticked); it sits beside Generate in the foot bar
        audioMode = { on -> val v = if (on) View.GONE else View.VISIBLE
            saveSeg.visibility = v; upSeg.visibility = v
            stepsTv.visibility = v; stepsSb.visibility = v; ratioLine.visibility = v; ratioRow.visibility = v; lockSw.visibility = v
            sizeSb.visibility = if (on || !sizeScalable(modelId)) View.GONE else View.VISIBLE
            sizeSbH.visibility = if (locked) View.GONE else sizeSb.visibility
            // 提示词比例识别的一组：跟尺寸卡一起（在扩展模式与歌曲模式下隐藏）
            ratioSw.visibility = v
            ratioSumVisible(if (on) false else promptRatioOn())
            // a song has no picture to save, share, enlarge or start from, nor settings to read from one
            img.visibility = v; albumRow.visibility = v; fromPicture.visibility = v
            scoutBtn.visibility = if (on || modelId == "sdxl" || modelId == "mage" || !Advanced.on) View.GONE else View.VISIBLE
            if (modelId == "mage") { stepsTv.visibility = View.GONE; stepsSb.visibility = View.GONE }      // made for its 4 steps
            reuse.visibility = if (modelId == "sdxl") View.GONE else View.VISIBLE      // it has no start picture yet
            countLabel.text = if (on) tr(R.string.songs) else tr(R.string.pictures)
            songBox.visibility = if (on) View.VISIBLE else View.GONE
            // on the song's screen the last song is in the player (not started); away from it nothing keeps playing
            if (!on) songs.pause()
            else if (songs.file == null) songDir(models.root).listFiles { x -> x.extension == "mp3" }?.maxByOrNull { it.lastModified() }?.let { loadSong(it) }
            else songs.onChange?.invoke()
            if (!on) buttons() }     // back from the song's screen: the picture's rows only when there is a picture
        audioMode?.invoke(modelId == "yue")
        pendingSeed?.let { seedEt.setText(it.toString()); pendingSeed = null; seedLook() }
        if (!models.has("upscale", chip!!)) up.visibility = View.GONE
        statusTv.setTextColor(MUTED); lastBitmap?.let { img.setImageBitmap(it) }; refresh()
        // the foot bar: the progress as a thin line over it, then delete (the picture on screen) and Generate
        // the status (a run's or a download's progress, up to two lines) with the temperatures at its right, and a download's
        // pause and cancel, sit in it too: they are what a run is watched by, so they stay in view wherever the screen is scrolled
        if (!nodeScreen) dock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(6), 0, 0)
            // the progress line with the temperatures at its right (the line alone when they are not shown), then the status with a
            // download's pause and cancel at its right: four rows became two, and the line is where the eye reads the temperatures
            val heatOn = Advanced.on && Advanced.showHeat
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                // with the temperatures beside it the line stays as an empty grey track between runs (the bar itself hides then,
                // and the temperatures alone at the right looked stray): the track behind, the bar over it when it shows
                if (heatOn) addView(android.widget.FrameLayout(this@MainActivity).apply {
                    // the track is an empty bar of the same kind, so its line is exactly as thick as the bar's (a plain 4dp strip was thicker)
                    addView(progress().apply { progress = 0 },
                        android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(4), Gravity.CENTER_VERTICAL))
                    addView(bar, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(4), Gravity.CENTER_VERTICAL)) },
                    LinearLayout.LayoutParams(0, px(4), 1f))
                else addView(bar, LinearLayout.LayoutParams(0, px(4), 1f))
                if (heatOn) addView(tempTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(10) })
                // without the temperatures the line's row goes away between runs (it left an empty strip over the foot bar) and comes back with the bar
                else { val row = this; fun follow(v: Int) { row.visibility = if (v == View.VISIBLE) View.VISIBLE else View.GONE }
                    (bar as? DockBar)?.onVis = { follow(it) }; follow(bar.visibility) } },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(18); rightMargin = px(18); bottomMargin = px(2) })
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(statusTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(downloadRow(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) }) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(18); rightMargin = px(18) })
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(18), px(6), px(18), px(10)); goRow = this
                addView(chatSmallBtn("提示词") { promptEtRef?.let { jumpTo(it) } }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
                addView(chatSmallBtn("图片") { if (this@MainActivity::img.isInitialized) jumpTo(img) }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
                addView(goBtn, LinearLayout.LayoutParams(0, px(44), 3f))
                goBtn.minimumHeight = 0; goBtn.includeFontPadding = false; goBtn.setPadding(px(6), 0, px(6), 0) }) }
        if (nodeScreen) goRow = null; showDownloadRow()      // the new foot bar's rows as the download stands
        // 图片操作三行：沉底（固定屏幕底部，紧凑版）或传统（跟在图片后面的内容流里）——由设置 pic_dock 决定
        val docked = prefs.getBoolean("pic_dock", true)
        if (docked) {
            // 沉底专属：独立按钮组（高度 27px≈40*2/3，字体 11f）、分类下拉并入放大行、上下间距 3px
            val dockH = 27
            val (saveDock, saveDockBtns) = chatSeg(listOf(tr(R.string.save), tr(R.string.history_fav), tr(R.string.share), tr(R.string.tr_delete_ok)), listOf(1f, 1f, 1f, 1f), dockH)
            saveDockBtns.forEach { it.textSize = 11f }
            saveDockBtns[0].setOnClickListener { saveShown() }
            favSeg = saveDockBtns[1]; saveDockBtns[1].setOnClickListener { favToggle() }
            saveDockBtns[2].setOnClickListener { shareLast() }
            saveDockBtns[3].setOnClickListener { delShown() }
            val (upDock, upDockBtns) = chatSeg(listOf("未分类", tr(R.string.upscale_2), tr(R.string.upscale_always), tr(R.string.use_as_start)), listOf(0.9f, 1f, 1.15f, 1.15f), dockH)
            dockCatBtn = upDockBtns[0]
            fun syncDockCat() { val t = lastFile?.let { historyTwinOf(it) ?: it }
                dockCatBtn?.text = if (t != null && AlbumClassify.category(t).isNotEmpty()) AlbumClassify.label(AlbumClassify.category(t)) else "未分类" }
            syncDockCat()
            upDockBtns.forEach { it.textSize = 11f }
            // 分类：向上弹出的下拉（PopupWindow showAsDropDown 改为 anchor 上方）
            upDockBtns[0].setOnClickListener {
                val names = listOf("未分类", "写实", "动漫", "3D", "NSFW")
                val vals = listOf(AlbumClassify.NONE, AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D, AlbumClassify.NSFW)
                val cur = lastFile?.let { f -> AlbumClassify.category(historyTwinOf(f) ?: f) } ?: ""
                var pop: android.widget.PopupWindow? = null
                val list = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(px(6), px(6), px(6), px(6)) }
                names.forEachIndexed { i, n ->
                    list.addView(android.widget.TextView(this).apply {
                        text = n; textSize = 13f; setTextColor(if (vals[i] == cur) ACCENT else INK); setPadding(px(14), px(11), px(14), px(11))
                        setOnClickListener { pop?.dismiss(); lastFile?.let { f -> val t = historyTwinOf(f) ?: f
                            AlbumClassify.setCategory(t, vals[i]); History.invalidate()
                            status(if (vals[i].isEmpty()) "已移至未分类" else "已归入「${AlbumClassify.label(vals[i])}」") } } })
                }
                pop = android.widget.PopupWindow(list, upDockBtns[0].width * 2, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
                    setBackgroundDrawable(round(CARD, 16).apply { setStroke(px(1), FIELD) }); elevation = px(8).toFloat()
                }
                // 向上弹出：anchor 上方
                upDockBtns[0].post { val loc = IntArray(2); upDockBtns[0].getLocationOnScreen(loc)
                    pop?.showAtLocation(upDockBtns[0], android.view.Gravity.NO_GRAVITY, loc[0], loc[1] - pop!!.contentView.measuredHeight - px(6)) }
            }
            upDockBtns[1].setOnClickListener { upscale() }
            upDockBtns[2].setOnClickListener {
                val v = !prefs.getBoolean("upscale_always", false)
                prefs.edit().putBoolean("upscale_always", v).apply()
                upDockBtns[2].text = if (v) tr(R.string.upscale_always_on) else tr(R.string.upscale_always)
            }
            upDockBtns[2].text = if (prefs.getBoolean("upscale_always", false)) tr(R.string.upscale_always_on) else tr(R.string.upscale_always)
            upDockBtns[3].setOnClickListener {
                val f = lastFile ?: return@setOnClickListener
                if (runCatching { f.copyTo(imgStart(), overwrite = true); File(cacheDir, "img_ref2.img").delete(); File(cacheDir, "img_ref3.img").delete(); imgMask().delete() }.isSuccess) {
                    loraLabel(); status(if (editMode()) tr(R.string.this_picture_is_the_reference_now) else tr(R.string.this_picture_is_the_start_image)) }
            }
            // 上一张/下一张：高度与按钮组一致（pager 原有按钮重设高度）
            val pagerRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            fun dockPage(label: String, on: () -> Unit) = button(label, on).apply {
                minHeight = 0; minimumHeight = 0; textSize = 11f; setPadding(px(10), 0, px(10), 0); gravity = Gravity.CENTER
                layoutParams = android.widget.LinearLayout.LayoutParams(0, px(dockH), 1f) }
            val dockPagerTv = android.widget.TextView(this).apply { textSize = 11f; setTextColor(MUTED); gravity = Gravity.CENTER; setSingleLine() }
            dockPagerTvD = dockPagerTv
            pagerRow.addView(dockPage("‹ 上一张") { showShot(shotAt - 1); picDockCenter() })
            pagerRow.addView(dockPagerTv, android.widget.LinearLayout.LayoutParams(0, px(dockH), 1.2f))
            pagerRow.addView(dockPage("下一张 ›") { showShot(shotAt + 1); picDockCenter() })
            // 折叠头（翻译模块形式：文字+箭头，样式=可用内存行）
            picDockFold = android.widget.TextView(this).apply {
                text = "▸ 图片操作"; textSize = 12f; setTextColor(MUTED)
                setOnClickListener { picDockOpen = !picDockOpen; prefs.edit().putBoolean("pic_dock_fold", picDockOpen).apply()
                    text = if (picDockOpen) "▾ 图片操作" else "▸ 图片操作"
                    listOf(saveDock, pagerRow, upDock).forEach { it.visibility = if (picDockOpen) View.VISIBLE else View.GONE } }
            }
            picDockOpen = prefs.getBoolean("pic_dock_fold", true)
            picDockFold?.text = if (picDockOpen) "▾ 图片操作" else "▸ 图片操作"
            picDockContent = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL
                setPadding(px(18), px(2), px(18), px(4))
                addView(picDockFold)
                addView(pagerRow, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(3) })
                addView(saveDock, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(3) })
                addView(upDock, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(3) })
                listOf(saveDock, pagerRow, upDock).forEach { it.visibility = if (picDockOpen) View.VISIBLE else View.GONE } }
        }
        val picRows: Array<out android.view.View> = if (docked) arrayOf() else arrayOf(askTv, reportTv!!, pager, saveRow, upRow)
        val tailRows: Array<out android.view.View> = if (nodeScreen) arrayOf(extendedDrawer())
            else (listOfNotNull(memTv, songBox, grid, albumRow, img, lockTv) + picRows.toList() + listOfNotNull(extendedDrawer().takeIf { Advanced.on && modelId != "mage" })).toTypedArray()
        nextKind = "main"; show(column(*listOfNotNull(
            line(LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(ImageView(this@MainActivity).apply { setImageDrawable(packageManager.getApplicationIcon(packageName)) }, LinearLayout.LayoutParams(px(34), px(34)).apply { marginEnd = px(10) })
                    val title = text("Metheus-Qing", 20f, true); addView(title)
                    // the advanced mode's badge beside the name, as long as the mode is on: its plate stands on the name's baseline
                    // (the row centres its children, which left the badge floating above the letters)
                    if (Advanced.on) Advanced.Badge(this@MainActivity).let { b ->
                        addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = px(6); gravity = Gravity.TOP })
                        // after layout: the plate stands on the title's baseline. The row centres the title against the taller icon, so
                        // lining the badge up with the row's bottom (as before) left it below the letters; centring it on the capitals
                        // made it float over a mostly lower-case name
                        b.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                            b.translationY = title.top + title.baseline - b.plateBottom() - b.top
                        }
                    } },
                // the album beside the settings: always one tap away
                LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
                    // small, so the name and the EX badge keep their room on a narrow phone
                    fun small(b: Button) = b.apply { minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0; textSize = 14f; setPadding(px(14), px(9), px(14), px(9)) }
                    addView(small(button("对话") { if (!running) chatDialog() }))
                    addView(small(button(tr(R.string.history_title)) { historyDialog() }))
                    // Settings as a gear: its word ran long in some languages (Einstellungen, Configurações, Настройки) and pressed the
                    // name and the badge out of their room. The text variation selector keeps it a plain glyph, not a coloured emoji
                    addView(small(button("⚙︎") { settings() }).apply { textSize = 19f; setPadding(px(14), 0, px(14), 0); contentDescription = tr(R.string.settings) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = px(6) }) }),
            noModelPanel,
            // the prompt box with its length counter in the bottom-left corner
            *(if (nodeScreen) arrayOf(graphCard(installed.first { it.id == modelId }.id, promptEt.text.toString()), slimGo()) else arrayOf(
            card(*listOfNotNull(modelRow, imgStartBtn.takeIf { modelId == "mage" }, startThumbs.takeIf { modelId == "mage" }, songTitleBox, promptTplRow(promptEt), android.widget.FrameLayout(this).apply {
                addView(field(promptEt).apply { setPadding(paddingLeft, paddingTop, paddingRight, px(34)) })
                addView(lenTv, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM).apply { leftMargin = px(14); bottomMargin = px(10) })
            }, lyricsBox, translationCard(), negBox).toTypedArray()),
            card(*listOfNotNull(stepsTv, stepsSb, ratioLine, ratioRow, lockSw, sizeSb, sizeSbH, sumRow, sumSb, ratioSw, loraBtn!!, line(field(seedEt), seedBtn), keepRow!!, denoiseBtn!!, maskBtn!!, fitBtn!!, yueLenBtn!!).toTypedArray()),
            card(foldBox("ext", "拓展", column(*listOfNotNull(startModeRow!!, imgStartBtn, startThumbs, refBoxV!!, countRow, scoutBtn, fromPicture).toTypedArray())) { if (imgStart().isFile) "已选起始图" else "" }))),
            *tailRows).toTypedArray()))
        if (!prefs.contains("auto_save")) askSaveMode()
    }

    /** node mode: the graph over the screen, Generate a thin line under it that also shows the progress, no other controls */
    // the node graph is kept in the code but cut off from the app: no switch in Settings, and an old "on" no longer opens it.
    // To bring it back: NODE_GRAPH = true (the switch in MainSettings shows with it)
    internal val nodeScreen get() = NODE_GRAPH && Advanced.on && Advanced.nodeGraph
    /** where the prompt box's text is kept: a song's style apart from the image models' prompt */
    internal fun promptKey(model: String) = if (model == "yue") "yue_style" else "prompt"
    /** a model's fixed prompt (the box over the prompt), "" when none */
    internal fun fixedPrompt(model: String) = if (model == "yue") "" else prefs.getString("fixed_prompt_$model", "")!!.trim()
    /** the prompt a picture is made with: the model's fixed prompt, then what was typed */
    internal fun withFixed(model: String, typed: String): String { val f = fixedPrompt(model)
        return when { f.isEmpty() -> typed; typed.isEmpty() -> f; else -> "$f, $typed" } }
    /** [box] with undo / redo for [et] on its top edge at the right: away from the translate button, so neither is hit for the other */
    internal fun undoRow(et: EditText, box: View): View {
        fun btn(icon: Int, d: Int) = android.widget.ImageView(this).apply { setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(INK)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE; setPadding(px(8), px(5), px(8), px(5)); contentDescription = tr(d) }
        val undo = btn(R.drawable.ic_undo, R.string.undo); val redo = btn(R.drawable.ic_redo, R.string.redo)
        var hist: TextHistory? = null
        fun dim() { undo.alpha = if (hist?.canUndo == true) 0.9f else 0.25f; redo.alpha = if (hist?.canRedo == true) 0.9f else 0.25f }
        hist = TextHistory(et) { dim() }; dim()
        undo.setOnClickListener { hist.undo() }; redo.setOnClickListener { hist.redo() }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = round(CARD, 15)
            val lp = { LinearLayout.LayoutParams(px(38), px(30)) }; addView(undo, lp()); addView(redo, lp()) }
        // the icons sit on the box's top edge at the right, half over it, on a patch of the page colour so the edge breaks around them
        return android.widget.FrameLayout(this).apply {
            addView(box, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(15) })
            addView(row, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(30), Gravity.TOP or Gravity.END).apply { rightMargin = px(14) }) }
    }
    /** the folding boxes' title lines, redrawn when their text changes from code */
    internal val foldRefresh = HashMap<String, () -> Unit>()
    /** [box] under a title line that folds it (kept per [key]); folded, the title shows the start of what is in it ([summary]) */
    internal fun foldBox(key: String, title: String, box: View, summary: () -> String): LinearLayout {
        val head = note("", 14f).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = px(44); setPadding(px(6), px(8), px(10), px(8)) }
        fun draw() { val open = !prefs.getBoolean("fold_$key", true); box.visibility = if (open) View.VISIBLE else View.GONE
            val s = summary().trim().replace('\n', ' ')
            head.foldArrow(MUTED, open); head.text = title + if (!open && s.isNotEmpty()) "  ·  " + (if (s.length > 40) s.take(40) + "…" else s) else "" }
        head.setOnClickListener { prefs.edit().putBoolean("fold_$key", !prefs.getBoolean("fold_$key", true)).apply(); draw() }
        foldRefresh[key] = { draw() }; draw()
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(head); addView(box) }
    }
    internal fun status(s: String) = runOnUiThread {
        statusTv.text = s   // the line sits in the foot bar, always on the screen: no box over it as well
        if (nodeScreen && this::goBtn.isInitialized) {
            if (running) goBtn.text = if (s.isEmpty()) tr(R.string.stop) else tr(R.string.stop) + "  ·  " + s
            else if (s.isNotEmpty()) android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    internal fun shareLast() { lastFile?.let { FileProvider.getUriForFile(this, "$packageName.share", it) }?.let { u -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) } }
    /** Generate as one thin line (node mode) */
    internal fun slimGo() = goBtn.apply { minHeight = px(40); minimumHeight = px(40); textSize = 14f; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END }

    internal val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    // the temperatures every 0.25 s while a picture is made; between runs, while the app is on screen, them and the free memory every 2 s
    // (both stayed at the run's last value, and the memory at what it was when the screen was built)
    @Volatile private var onScreen = false
    private var idleAt = 0L
    override fun onResume() { super.onResume(); onScreen = true }
    override fun onPause() { super.onPause(); onScreen = false }
    override fun onDestroy() {
        if (instance === this) instance = null   // mod
        songs.onChange = null; songs.release(); if (LocalApi.act === this) LocalApi.act = null; super.onDestroy()
    }

    internal val tick = object : Runnable {
        override fun run() {
            val heatOn = Advanced.on && Advanced.showHeat && this@MainActivity::tempTv.isInitialized
            if (heatOn) heatLine(running)
            if (running && this@MainActivity::bar.isInitialized) {
                if (heatOn) tempTv.text = heat()
                if (this@MainActivity::goBtn.isInitialized && !nodeScreen) {
                    val d = ((System.currentTimeMillis() / 400) % 3).toInt()
                    goBtn.text = "图片生成中" + ".".repeat(d + 1)
                }
            } else if (onScreen && android.os.SystemClock.uptimeMillis() - idleAt >= 2000) {
                idleAt = android.os.SystemClock.uptimeMillis()
                if (heatOn) tempTv.text = heat()
                showMemory()
            }
            ticker.postDelayed(this, 250)
        }
    }
    /** Extended mode: the NPU's temperature (the hottest nspss thermal zone, where the phone has them readable) and the battery's. */
    // the NPU's zones (type nsp*) found once: walking every thermal zone's name each 0.25 s was most of this
    private val npuZones: List<File> by lazy { runCatching { File("/sys/class/thermal").listFiles()?.filter { z ->
        runCatching { File(z, "type").readText().trim() }.getOrNull()?.startsWith("nsp") == true }?.map { File(it, "temp") } }.getOrNull().orEmpty() }
    internal fun heat(): String {
        val npu = npuZones.mapNotNull { f -> runCatching { f.readText().trim().toInt() / 1000f }.getOrNull() }.maxOrNull()
        val bat = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        return listOfNotNull(npu?.let { "NPU %.0f°C".format(it) }, if (bat >= 0) tr(R.string.battery) + " %.0f°C".format(bat / 10f) else null).joinToString(" · ")
    }
    private var heatOneLine = false
    /** With the temperatures beside it: while a run goes the status is kept to one line, its text made smaller (13 down to 10) to fit, and its height
     *  held at one 13 sp line, so the picture under it stays put; between runs it is a normal wrapping line again for longer messages */
    private fun heatLine(on: Boolean) {
        if (on == heatOneLine) return; heatOneLine = on
        statusTv.apply {
            if (minHeight == 0) { textSize = 13f; minHeight = lineHeight }
            if (on) { maxLines = 2; setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }
            else { setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE); textSize = 13f; maxLines = 5 }
        }
    }
    internal fun hhmm(sec: Long) = if (sec >= 60) tr(R.string.m_s, sec / 60, "%02d".format(sec % 60)) else tr(R.string.s, sec)
    /** "1m 05s left": one format for every language, so the progress line never grows past one line */
    internal fun leftStr(sec: Long) = tr(R.string.yue_left).format(hhmm(sec))
    /** A finished run's time to a tenth of a second (the running lines keep whole seconds: tenths there only flicker) */
    internal fun hhmm1(ms: Long): String { val t = (ms + 50) / 100; val sec = t / 10; val f = if (sec >= 60) "%02d.%d" else "%d.%d"
        return if (sec >= 60) tr(R.string.m_s, sec / 60, f.format(sec % 60, t % 10)) else tr(R.string.s, f.format(sec, t % 10)) }

    /** One picture to make. seed null = a random one. */
    data class Job(val prompt: String, val steps: Int, val seed: Long?, val w: Int, val h: Int, val model: String = "krea",
                   val loras: List<Pair<String, Int>> = emptyList(), val raw: String? = null, val format: String = "rgb",
                   val sampler: String? = null, val scheduler: String? = null)

    internal var loraRefill: (() -> Unit)? = null
    internal var dlRow: android.widget.LinearLayout? = null
    internal var goRow: View? = null                    // the foot bar's delete and Generate: out of the way while a download runs (its own pause and cancel are there)
    internal var dlPause: android.widget.Button? = null

    /** A picked .safetensors: copied into the cache, converted for the model on screen, and selected. */
    @Deprecated("the platform's simple result callback is enough for one picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_ALBUM_MOVE_IN) { albumMoveInResult(resultCode == RESULT_OK); return }
        if (requestCode == REQ_ALBUM_TREE) { if (resultCode == RESULT_OK && uri != null) kromaFolderPicked(uri); return }
        if (requestCode == REQ_ALBUM_DELETE) { Logs.add("album delete: ${if (resultCode == RESULT_OK) "done" else "kept"}"); albumRefresh?.invoke(); return }
        if (requestCode == PICK_MODEL && resultCode == RESULT_OK && uri != null) { importModel(uri); return }
        if (requestCode == SAVE_AS) { if (resultCode == RESULT_OK && uri != null) savedAs(uri); return }
        if (requestCode == PICK_ART && resultCode == RESULT_OK && uri != null) { setSongArt(uri); return }
        if (requestCode == PICK_GRAPH_IMAGE && resultCode == RESULT_OK && uri != null) {
            // a Start image node's picture: a copy in the app's files (the graph keeps its path)
            val g = graph; val n = g?.node(graphImageNode)
            if (n != null) runCatching {
                val f = File(filesDir, "graph_images/${n.id}_${System.currentTimeMillis()}.img").apply { parentFile?.mkdirs() }
                contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }; upright(f)
                n.p["path"]?.let { File(it) }?.takeIf { it.isFile && it.parentFile?.name == "graph_images" }?.delete()
                n.p["path"] = f.absolutePath; Graph.save(graphFile(), g)
            }.onFailure { Logs.add("graph image: ${it.message}") }
            route(); return
        }
        if (requestCode == PICK_CHAT_IMG && resultCode == RESULT_OK && uri != null) { onChatImagePicked?.invoke(uri); return }
        if (requestCode == PICK_META && resultCode == RESULT_OK && uri != null) {
            val png = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            val text = png?.let { PngMeta.read(it) }
            if (text == null) status(tr(R.string.no_kroma_settings_in_that_picture))
            else applyPictureMeta(text)
            return
        }
        if (requestCode == PICK_MOSS_REF) {
            if (resultCode == RESULT_OK && uri != null) { val f = refPic(); refPaint().delete()
                runCatching { contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }; upright(f); Logs.add("reference set") }.onFailure { f.delete(); Logs.add("reference: ${it.message}") }
                route() }
            return
        }
        if (requestCode == PICK_IMG_START && resultCode == RESULT_OK && (uri != null || data?.clipData != null)) {
            // Klein takes up to three references (a multiple pick): the first in imgStart, the others after it (imgRefs). Picked
            // pictures go into the free slots after the ones already there; img2img's single start picture is replaced
            val uris = data?.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(uri)
            val dst = if (editMode()) refSlots().filter { !it.isFile }
                      else { imgMask().delete(); if (noStart()) prefs.edit().putString("start_mode_$loraModel", "edit").apply(); refSlots().onEach { it.delete() } }   // a mask belongs to the picture it was painted on
            if (uris.size > dst.size) status(tr(R.string.up_to_3_references_remove_one))
            for ((i, u) in uris.take(dst.size).withIndex()) runCatching { contentResolver.openInputStream(u)?.use { inp -> dst[i].outputStream().use { o -> inp.copyTo(o) } }; upright(dst[i]) }
                .onFailure { Logs.add("start image ${i + 1}: ${it.message}") }
            Logs.add("start image(s) set: ${imgRefs().size}")
            route(); return
        }
        if (requestCode != PICK_LORA || resultCode != RESULT_OK || uri == null) return
        val shown = runCatching { contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull() ?: "lora"
        val name = shown.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().take(40).ifEmpty { "lora" }
        status(tr(R.string.converting_the_lora))
        // 第 5 项：进度弹窗（LoRA 框保持打开），导入结束才关闭
        val bd = BusyDialog(this, tr(R.string.lora_importing)).apply { show(); text(tr(R.string.converting_the_lora)) }
        thread {
            val msg = importLora(name, fetch = { tmp -> contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } } })
            bd.dismiss()
            runOnUiThread { android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    /** The last picture the filter blurred (never one it discarded), held in memory only: picture, file name, metadata. */
    @Volatile internal var blurred: Triple<Bitmap, String, String>? = null

    /** Whether pictures the filter flagged are shown as they are: a setting, and only in the edition that has it. */
    internal fun showsAdult() = BuildConfig.ADULT_OPTION && prefs.getBoolean("adult", false)

    internal fun availMb(): Long = android.app.ActivityManager.MemoryInfo().also { getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.availMem shr 20
    internal fun showMemory() { if (!this::memTv.isInitialized) return
        // the battery's temperature beside it (the NPU's stays in extended mode: a busy NPU reads 90°C, which alarms)
        val bat = runCatching { registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1 }.getOrDefault(-1)
        memTv.text = tr(R.string.free_memory, "%.1f GB".format(availMb() / 1024.0)) + (if (bat >= 0 && !(Advanced.on && Advanced.showHeat)) "  ·  " + tr(R.string.battery) + " %.0f°C".format(bat / 10f) else "") +
            (if (BuildConfig.CLOSE_APPS) "  ·  " + tr(R.string.close_other_apps) else "") }

    /**
     * Asks the system to end the background processes of the other apps with a launcher icon. It is the most an ordinary app
     * may do (nothing running in the foreground or as a service is touched), and what it gives depends on the phone.
     */
    internal fun freeMemory() {
        if (running || !BuildConfig.CLOSE_APPS) return
        val before = availMb()
        thread {
            val am = getSystemService(android.app.ActivityManager::class.java)
            val pkgs = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.packageName }.toSet() - packageName
            pkgs.forEach { runCatching { am.killBackgroundProcesses(it) } }
            Thread.sleep(1500)
            val after = availMb(); Logs.add("memory: ${pkgs.size} apps asked to stop, ${before}MB -> ${after}MB available")
            runOnUiThread { showMemory() }
            status(tr(R.string.memory_freed, "%.1f GB".format(before / 1024.0), "%.1f GB".format(after / 1024.0)) + "\n" + tr(R.string.more_memory_is_faster))
        }
    }

    internal val pagerReady get() = ::pager.isInitialized     /* for the files the activity is split into (isInitialized needs the class) */
    internal val saveBtnReady get() = ::saveBtn.isInitialized
    internal val barReady get() = ::bar.isInitialized     /* for the files the activity is split into (isInitialized needs the class) */

    companion object {
        /** 接口服务用：App 打开期间一直有值；null = 需要先打开一次 App */
        @Volatile internal var instance: MainActivity? = null

        internal const val PICK_LORA = 41
        internal const val PICK_MODEL = 42
        internal const val PICK_META = 46
        internal const val PICK_CHAT_IMG = 48
        internal const val PICK_ART = 47
        internal const val PICK_IMG_START = 45
        internal const val PICK_MOSS_REF = 49
        internal const val PICK_GRAPH_IMAGE = 44
        internal const val SAVE_AS = 48
        const val REPO_URL = "https://github.com/Pixfanthav/Kroma"     // the public source repository
        // Krea 2 Community License 3.1(b): a distributed model's name starts with "Krea". One name per chip:
        // each chip's set is its own compiled model.
        /** the built-in Anima's version, shown in its name (people training LoRAs need to know it) */
        @Volatile var animaVer = "1.1"
        fun modelName(c: Chip, id: String = "krea", fmt: String = "fp16") = (ModelKind.of(id) ?: ModelKind.KREA).full + (if (id == "anima") " $animaVer" else "") + " (for ${c.npu} NPU, $fmt)"
    }
}
