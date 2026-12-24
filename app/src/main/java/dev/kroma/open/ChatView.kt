package dev.kroma.open

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 对话式生成：一个接云端 LLM 的聊天页。
 *  - 入口在主页顶栏（"对话"）；LLM 配置独立于翻译模块（URL/Key/模型/额外 JSON/流式），温度与 max tokens 对话独立。
 *  - 系统预设 = messages 模板（JSON 数组）：content 里用 $0/变量；裸 $1/$2 单独占一个元素位，发送时展开成真实的 user/assistant 消息流。
 *  - 预设在对话里的 token 统计按展开后的模板算（$0/$1/$2/变量都算进去）。
 *  - 助手回复里 <lora_img>…</lora_img>（标签名可在配置里改）渲染成生成卡片：双击提示词可临时修改，点生成按主界面
 *    当前的模型/尺寸/步数/LoRA 出图；进度条和状态行跟主页同步，完成后直接显示原始分辨率大图，点图放大预览。
 *  - 生成结果不另存：只在历史图片的 json 里打上卡片标记，重进对话时按标记从历史里找回来。
 *  - 图片附件需要打开「发送图片（视觉）」开关：来源 = 最近一次生成 / 历史图片 / 手机相册。
 */

private const val CHAT_TAG_RE = "(?is)<%s>(.*?)</%s>"

internal fun MainActivity.chatSmallBtn(label: String, on: () -> Unit): TextView = button(label) { on() }.apply {
    setTextSize(10f); minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
    setAllCaps(false); setPadding(px(6), px(4), px(6), px(4))
}

/** 对话页里的一段式按钮组：同一圆角底、中间细分隔线、无额外间距（和主页提示词模板那一行同款） */
internal fun MainActivity.chatSeg(labels: List<String>, weights: List<Float>, h: Int): Pair<LinearLayout, List<TextView>> {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = round(FIELD, 12)
    }
    val out = ArrayList<TextView>()
    labels.forEachIndexed { i, s ->
        if (i > 0) box.addView(View(this).apply { setBackgroundColor(HAIR) }, LinearLayout.LayoutParams(px(1), px(h)))
        val tv = TextView(this).apply {
            text = s; textSize = 12.5f; setTextColor(INK); gravity = Gravity.CENTER; setSingleLine()
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false
            setPadding(px(2), 0, px(2), 0); isClickable = true; isFocusable = true
            background = ripple(round(Color.TRANSPARENT, 12), 12)
        }
        out.add(tv)
        box.addView(tv, LinearLayout.LayoutParams(0, px(h), weights.getOrElse(i) { 1f }))
    }
    return box to out
}

/** 输入框/多行编辑框的滑动惯性：松手后按速度继续滚一段（不改 EditText 自身的触摸与选择） */
private fun MainActivity.flingBoost(et: EditText, factor: Float) {
    var vt: android.view.VelocityTracker? = null
    var sc: OverScroller? = null
    et.setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sc?.abortAnimation(); sc = null
                vt?.recycle()
                vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> vt?.addMovement(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle(); vt = null
                if (e.actionMasked == MotionEvent.ACTION_UP && kotlin.math.abs(vy) > 600f) {
                    // 夹紧在文本实际可滚动范围内：飞出内容区会被光标/重绘拽回来，看起来就是乱跳
                    val lm = et.layout ?: return@setOnTouchListener false
                    val visH = et.height - et.paddingTop - et.paddingBottom
                    val maxScroll = maxOf(0, lm.height + et.paddingTop + et.paddingBottom - et.height)
                    if (maxScroll <= 0) return@setOnTouchListener false
                    val scroller = OverScroller(v.context)
                    val start = et.scrollY.coerceIn(0, maxScroll)
                    scroller.fling(0, start, 0, (vy * factor).toInt(), 0, 0, 0, maxScroll)
                    sc = scroller
                    var last = start
                    et.postOnAnimation(object : Runnable {
                        override fun run() {
                            if (!scroller.computeScrollOffset()) return
                            val y = scroller.currY
                            et.scrollBy(0, y - last); last = y
                            et.postOnAnimation(this)
                        }
                    })
                }
            }
        }
        false
    }
}

internal fun MainActivity.chatDialog() {
    val act = this
    val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar)   // 非全屏：保留系统通知状态栏
    var conv = ChatStore.load(this, ChatStore.currentId(this))
        ?: ChatStore.Conv(ChatStore.newId(), "新对话", ChatStore.presetId(this))
    ChatStore.setCurrent(this, conv.id)
    var sending = false          // 模型输出中（禁用发送；与生图无关）
    val pendingImages = ArrayList<String>()
    var liveBox: LinearLayout? = null
    var liveView: TextView? = null

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); fitsSystemWindows = true
        setPadding(px(8), 0, px(8), px(6))
    }

    // ── 顶栏：标题独占一行（不换行），按钮组在下一行 ──
    root.addView(text("对话式生成", 17f, true).apply {
        maxLines = 1; setSingleLine(); ellipsize = TextUtils.TruncateAt.END
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    var rebuild: () -> Unit = {}
    var tokenLine: () -> Unit = {}
    var refreshAttach: () -> Unit = {}
    var send: () -> Unit = {}
    var pickChatImage: () -> Unit = {}
    var editMsg: (Int) -> Unit = {}
    var setLive: (String?) -> Unit = {}
    var previewPreset: ((String) -> String)? = null

    val (headGroup, headSegs) = chatSeg(
        listOf("新对话", "记录", "预设", "配置", "关闭"),
        listOf(1.3f, 1f, 1f, 1f, 0.85f), 30)
    root.addView(headGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(30)).apply { topMargin = px(2) })
    headSegs[0].setOnClickListener {
        conv = ChatStore.Conv(ChatStore.newId(), "新对话", ChatStore.presetId(this))
        ChatStore.setCurrent(this, conv.id)
        pendingImages.clear(); refreshAttach(); setLive(null); rebuild(); tokenLine()
    }
    headSegs[1].setOnClickListener {
        chatRecordsDialog { c -> conv = c; pendingImages.clear(); refreshAttach(); setLive(null); rebuild(); tokenLine() }
    }
    headSegs[2].setOnClickListener {
        chatPresetsDialog({ rebuild(); tokenLine() }) { tpl -> previewPreset?.invoke(tpl) ?: "预览不可用" }
    }
    headSegs[3].setOnClickListener { chatConfigDialog { tokenLine() } }
    headSegs[4].setOnClickListener { dlg.dismiss() }

    // ── 消息区 ──
    val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = true }
    val msgsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4), 0, px(4)) }
    scroll.addView(msgsBox)
    root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    // ── 状态行（token 估算 / 思考中 / 错误） ──
    val statusLine = note("", 11f).apply { maxLines = 2; ellipsize = null }
    root.addView(statusLine)

    // ── 附件预览 ──
    val attachRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(0, px(4), 0, 0) }
    root.addView(attachRow)

    // ── 输入区 ──
    val inEt = EditText(this).apply {
        hint = "描述你想生成的内容，或与助手对话…"; minLines = 2; maxLines = 12; gravity = Gravity.TOP
        setTextSize(15f); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
    flingBoost(inEt, 3.5f)
    root.addView(field(inEt), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })

    val (inGroup, inSegs) = chatSeg(listOf("图片", "联网", "发送"), listOf(1f, 0.9f, 2.1f), 40)
    val webSeg = inSegs[1]
    val sendSeg = inSegs[2].apply { setTextColor(ACCENT); setTypeface(null, Typeface.BOLD) }
    root.addView(inGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40)).apply { topMargin = px(6) })
    inSegs[0].setOnClickListener { pickChatImage() }
    var webOn = ChatStore.webSearch(this)
    fun paintWeb() { webSeg.text = if (webOn) "联网·开" else "联网"; webSeg.setTextColor(if (webOn) ACCENT else INK) }
    paintWeb()
    webSeg.setOnClickListener {
        webOn = !webOn
        prefs.edit().putBoolean("chat_web", webOn).apply()
        paintWeb()
        Toast.makeText(act, if (webOn) "联网搜索：开（发送时自动搜索资料并附给模型）" else "联网搜索：关", Toast.LENGTH_SHORT).show()
    }
    inSegs[2].setOnClickListener { send() }

    val scrollBottom = { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    // ── 消息渲染 ──
    fun bubble(fill: Int, stroke: Int? = null): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(px(12), px(9), px(12), px(9))
        background = round(fill, 14).apply { if (stroke != null) setStroke(px(1) + 1, stroke) }
    }

    fun addTextSeg(parent: LinearLayout, t: String, ink: Int) {
        if (t.isBlank()) return
        parent.addView(TextView(this).apply {
            text = t.trim('\n'); textSize = 14.5f; setTextColor(ink); setLineSpacing(0f, 1.2f)
            maxLines = Int.MAX_VALUE; ellipsize = null
        })
    }

    fun timeText(ms: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    /** 生成卡片里的提示词临时修改（只影响本次生成，不改对话记录） */
    fun promptEdit(cur: String, onDone: (String) -> Unit) {
        val et = field(EditText(this).apply {
            setText(cur); minLines = 3; gravity = Gravity.TOP; setTextSize(13f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        })
        AlertDialog.Builder(this).setTitle("临时修改提示词")
            .setView(ScrollView(this).apply { addView(column(note("只对这次生成生效，不改动对话记录。"), et)) })
            .setPositiveButton("确定") { _, _ ->
                val t = et.text.toString().trim(); if (t.isNotEmpty()) onDone(t)
            }
            .setNegativeButton(tr(R.string.cancel), null).show().also { it.window?.setBackgroundDrawable(round(CARD, 20)) }
    }

    /** 发出一次对话请求并追加回复（发送按钮与「重新生成」共用） */
    fun fire(myConv: ChatStore.Conv, text: String, imgs: List<String>, history: List<ChatEngine.Round>) {
        sending = true
        sendSeg.isEnabled = false; sendSeg.isClickable = false; sendSeg.setTextColor(MUTED); sendSeg.alpha = 0.5f
        rebuild()
        statusLine.text = "模型输出中…"
        val useStream = ChatStore.stream(act)
        val useWeb = ChatStore.webSearch(act)
        setLive(if (useStream) "" else null)
        Thread {
            val vars = ChatStore.vars(act)
            val tpl = ChatStore.preset(act)?.msgs ?: ChatStore.defaultPresetMsgs()
            var input = text
            if (useWeb && input.isNotEmpty()) {
                runOnUiThread { if (conv === myConv) statusLine.text = "正在联网搜索…" }
                ChatEngine.webSearch(input, Logs::add)?.let { res ->
                    input = input + "\n\n[以下是刚联网搜索到的资料，供参考、可能过时；引用时请注明来源链接]\n" + res
                } ?: runOnUiThread {
                    if (conv === myConv) Toast.makeText(act, "联网搜索失败，按无搜索继续", Toast.LENGTH_SHORT).show()
                }
            }
            val msgs = ChatEngine.buildMessages(tpl, input, history, ChatStore.rounds(act), vars, imgs, ChatStore.vision(act))
            val reply = if (msgs == null) null
            else if (useStream) ChatEngine.cloudChatStream(act, msgs, { acc ->
                runOnUiThread { if (dlg.isShowing && conv === myConv) setLive(acc) }
            }, Logs::add)
            else ChatEngine.cloudChat(act, msgs, Logs::add)
            runOnUiThread {
                sending = false
                sendSeg.isEnabled = true; sendSeg.isClickable = true; sendSeg.setTextColor(ACCENT); sendSeg.alpha = 1f
                setLive(null)
                if (reply == null) {
                    statusLine.text = "请求失败：检查网络 / 独立 LLM 配置 / 预设 JSON（详情见日志）"
                    tokenLine()
                } else {
                    statusLine.text = ""
                    myConv.messages.add(ChatStore.Msg("assistant", reply, emptyList(), System.currentTimeMillis()))
                    ChatStore.save(act, myConv)
                    if (conv === myConv) { rebuild(); tokenLine() }
                }
            }
        }.start()
    }

    /** 重新生成最后一条 AI 回复：去掉这条回复（及其后的消息），用它前面的最后一条用户消息重发 */
    fun regenerate(mi: Int) {
        if (sending) return
        if (running) { Toast.makeText(act, "正在生图，等这张完成再发", Toast.LENGTH_SHORT).show(); return }
        val c0 = conv
        if (mi !in c0.messages.indices || c0.messages[mi].role == "user") return
        val ui = (mi - 1 downTo 0).firstOrNull { c0.messages[it].role == "user" }
        if (ui == null) { Toast.makeText(act, "这条回复前没有用户消息", Toast.LENGTH_SHORT).show(); return }
        val text = c0.messages[ui].text
        val imgs = c0.messages[ui].images
        while (c0.messages.size > ui + 1) c0.messages.removeAt(c0.messages.size - 1)
        ChatStore.save(act, c0)
        val history = ChatEngine.roundsOf(c0.messages.dropLast(1))
        fire(c0, text, imgs, history)
    }

    /** 生成卡片：<lora_img> 内容 → 提示词 + 生成按钮 + 进度 + 原图 */
    fun genCard(container: LinearLayout, prompt0: String, mi: Int, cardIdx: Int) {
        var prompt = prompt0
        // 用会话 id + 消息时间 + 卡片序号作为历史图片标记，消息改了/删了前面的也不影响
        val key = "${conv.id}:${conv.messages[mi].time}:$cardIdx"
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(10), px(12), px(10)) }
        card.background = round(FIELD, 12).apply { setStroke(px(1), HAIR) }
        val promptTv = TextView(this).apply {
            text = prompt; textSize = 14f; setTextColor(INK); setLineSpacing(0f, 1.15f); maxLines = Int.MAX_VALUE; ellipsize = null
        }
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                promptEdit(prompt) { prompt = it; promptTv.text = it }
                return true
            }
        })
        promptTv.setOnTouchListener { _, e -> gd.onTouchEvent(e) }
        card.addView(promptTv)

        val status = note("", 11f)
        val pb = progress().apply { visibility = View.GONE; max = 100 }
        val img = ImageView(this).apply {
            visibility = View.GONE; adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
        }
        fun showFile(f: File) {
            // 原始分辨率的大图（只把色深降到 RGB_565 省一半内存，不缩小尺寸）
            val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 })
            if (bmp != null) {
                img.setImageBitmap(bmp); img.visibility = View.VISIBLE
            // 点图片 → 历史单张预览（复制提示词/收藏/保存/移入分类/删除等底部操作齐全）；删了图回来同步清卡片
            img.setOnClickListener { if (f.isFile) openHistoryFile(f, {
                if (!f.isFile) { img.setImageDrawable(null); img.visibility = android.view.View.GONE; status.text = "图片已删除" }
            }, History.list(act)) }
            }
            status.text = "已生成 · 点图片可放大 / 保存等"
        }
        // 历史里已有这张卡片的生成结果：直接按标记找回来显示
        History.byTag(this, "chat_card", key)?.takeIf { it.isFile }?.let { showFile(it) }

        var genBtn: Button = button("", {})
        genBtn = button(tr(R.string.generate)) {
            if (running) { Toast.makeText(act, "已有生成任务在进行", Toast.LENGTH_SHORT).show(); return@button }
            ChatStore.pendingCard = key
            val err = chatGenerate(prompt)
            if (err != null) { ChatStore.pendingCard = ""; Toast.makeText(act, err, Toast.LENGTH_LONG).show(); return@button }
            val before = History.all(act).firstOrNull()?.path
            genBtn.isEnabled = false
            pb.isIndeterminate = true; pb.progress = 0; pb.visibility = View.VISIBLE
            status.text = "准备中…"
            val h = Handler(Looper.getMainLooper())
            fun poll() {
                if (running) {
                    // 和主页同一条进度条、同一行状态文字（包含“编码中…”“第 n 步”等）
                    act.mainBarOrNull()?.let { b ->
                        pb.isIndeterminate = b.isIndeterminate
                        pb.max = if (b.max > 0) b.max else 100
                        pb.progress = b.progress
                    }
                    act.mainStatusOrNull()?.let { status.text = it.text.toString().ifEmpty { "准备中…" } }
                    h.postDelayed(::poll, 250)
                } else {
                    pb.visibility = View.GONE
                    val f = History.all(act).firstOrNull()?.takeIf { it.isFile && it.path != before }
                    if (f != null) {
                        History.tag(f, "chat_card", key)
                        showFile(f)
                        status.text = "完成 · 已存入历史"
                    } else { status.text = "未生成（已停止或失败）"; ChatStore.pendingCard = "" }
                    genBtn.isEnabled = true
                }
            }
            h.postDelayed(::poll, 250)
        }
        genBtn.setTextSize(13f); genBtn.minHeight = px(36); genBtn.minimumHeight = px(36)
        card.addView(genBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(36)).apply { topMargin = px(6) })
        card.addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        card.addView(status)
        card.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        container.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
    }

    /** 助手消息：普通文字 + <tag> 段渲染成生成卡片 */
    fun renderAssistant(parent: LinearLayout, text: String, mi: Int) {
        parent.removeAllViews()
        val tag = Regex.escape(ChatStore.tag(this))
        val re = Regex(CHAT_TAG_RE.format(tag, tag))
        var last = 0; var any = false; var cardIdx = 0
        for (m in re.findAll(text)) {
            if (m.range.first > last) { addTextSeg(parent, text.substring(last, m.range.first), INK); any = true }
            genCard(parent, m.groupValues[1].trim(), mi, cardIdx++)
            any = true
            last = m.range.last + 1
        }
        if (last < text.length) { addTextSeg(parent, text.substring(last), INK); any = true }
        if (!any) addTextSeg(parent, text, INK)
    }

    fun renderMsg(m: ChatStore.Msg, mi: Int) {
        val user = m.role == "user"
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4), 0, px(4)) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val bubble = bubble(if (user) FIELD else CARD, if (user) ACCENT else null)
        if (user) {
            wrap.gravity = Gravity.END
            bubble.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        if (user) addTextSeg(bubble, m.text.ifEmpty { "[图片]" }, INK) else renderAssistant(bubble, m.text, mi)
        for (p in m.images) {
            val iv = ImageView(this).apply {
                adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(ChatStore.bitmapOf(p, 720))
            }
            bubble.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        }
        fun menu() {
            val items = ArrayList(listOf("编辑", "删除", "复制文本"))
            if (!user && mi == conv.messages.size - 1) items.add("重新生成")   // 只有最后一条 AI 回复给重新生成
            AlertDialog.Builder(act).setTitle(if (user) "用户消息" else "模型回复")
                .setItems(items.toTypedArray()) { _, which ->
                    when (items[which]) {
                        "编辑" -> editMsg(mi)
                        "删除" -> AlertDialog.Builder(act).setMessage("删除这条消息？")
                            .setPositiveButton("删除") { _, _ ->
                                if (mi in conv.messages.indices) {
                                    conv.messages.removeAt(mi); ChatStore.save(act, conv); rebuild(); tokenLine()
                                }
                            }
                            .setNegativeButton(tr(R.string.cancel), null).show()
                        "重新生成" -> regenerate(mi)
                        else -> {
                            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("chat", m.text))
                            Toast.makeText(act, tr(R.string.history_copied), Toast.LENGTH_SHORT).show()
                        }
                    }
                }.show()
        }
        val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        foot.addView(TextView(this).apply {
            text = timeText(m.time); textSize = 10f; setTextColor(MUTED); gravity = if (user) Gravity.END else Gravity.START
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(TextView(this).apply {
            text = "⋯"; textSize = 15f; setTextColor(MUTED); setPadding(px(10), 0, px(2), px(2))
            setOnClickListener { menu() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bubble.addView(foot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(1) })
        // 长按也可打开同一菜单：编辑 / 删除 / 复制
        bubble.setOnLongClickListener { menu(); true }
        wrap.addView(bubble, lp)
        msgsBox.addView(wrap)
    }

    rebuild = {
        msgsBox.removeAllViews()
        liveBox = null; liveView = null
        for (i in conv.messages.indices) renderMsg(conv.messages[i], i)
        if (conv.messages.isEmpty()) msgsBox.addView(note("开始新的对话。顶部可换预设；长按消息可编辑或删除；发送前可在配置里打开图片（视觉）。", 13f).apply {
            setPadding(0, px(20), 0, px(20)); gravity = Gravity.CENTER
        })
        scrollBottom()
    }

    editMsg = { mi ->
        if (mi in conv.messages.indices) {
            val old = conv.messages[mi]
            val et = field(EditText(this).apply {
                setText(old.text); minLines = 4; gravity = Gravity.TOP
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            })
            AlertDialog.Builder(this).setTitle("编辑消息")
                .setView(ScrollView(this).apply { addView(column(et)) })
                .setPositiveButton("保存") { _, _ ->
                    val nt = et.text.toString().trim()
                    conv.messages[mi] = old.copy(text = nt)
                    ChatStore.save(this, conv)
                    rebuild(); tokenLine()
                }
                .setNegativeButton(tr(R.string.cancel), null).show().also { it.window?.setBackgroundDrawable(round(CARD, 20)) }
        }
    }

    // 流式输出时的临时气泡（完成后换成正常的消息渲染）
    setLive = { text ->
        if (text == null) {
            liveBox?.let { msgsBox.removeView(it) }
            liveBox = null; liveView = null
        } else {
            if (liveBox == null) {
                val b = bubble(CARD)
                val tv = TextView(this).apply {
                    textSize = 14.5f; setTextColor(INK); setLineSpacing(0f, 1.2f); maxLines = Int.MAX_VALUE; ellipsize = null
                }
                b.addView(tv)
                msgsBox.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
                liveBox = b; liveView = tv
            }
            liveView?.text = text
            scrollBottom()
        }
    }

    fun refreshAttachNow() {
        attachRow.removeAllViews()
        attachRow.visibility = if (pendingImages.isEmpty()) View.GONE else View.VISIBLE
        for (p in pendingImages) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(2), 0, px(2), 0) }
            val iv = ImageView(this).apply { setImageBitmap(ChatStore.bitmapOf(p, 360)); scaleType = ImageView.ScaleType.CENTER_CROP }
            cell.addView(iv, LinearLayout.LayoutParams(px(72), px(72)))
            cell.addView(TextView(this).apply {
                text = "✕"; textSize = 12f; setTextColor(MUTED); gravity = Gravity.CENTER
                setOnClickListener { pendingImages.remove(p); refreshAttach() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            attachRow.addView(cell)
        }
        tokenLine()
    }
    refreshAttach = { refreshAttachNow() }

    // token 估算（按预设展开后的内容算，$0/$1/$2/变量都算进去；防抖）
    val tokHandler = Handler(Looper.getMainLooper())
    var tokPending = 0
    tokenLine = {
        if (!sending) {
            val my = ++tokPending
            val text = inEt.text.toString()
            val histMsgs = conv.messages.toList()
            Thread {
                val vars = ChatStore.vars(act)
                val tpl = ChatStore.preset(act)?.msgs ?: ChatStore.defaultPresetMsgs()
                val history = ChatEngine.roundsOf(histMsgs)
                val n = ChatEngine.estimateTemplate(act, models.root, tpl, text, history, ChatStore.rounds(act), vars,
                    if (ChatStore.vision(act)) pendingImages.size else 0)
                runOnUiThread {
                    if (my != tokPending || !dlg.isShowing) return@runOnUiThread
                    statusLine.text = if (n == null) "预设 JSON 无效（预设 → 编辑里修复）" else "当前预设 ≈$n tokens（含 $1/$2/变量与本次输入）"
                }
            }.start()
        }
    }

    // ── 发送 ──
    send = {
        if (!sending) {
            val text = inEt.text.toString().trim()
            if (text.isNotEmpty() || pendingImages.isNotEmpty()) {
                if (!running) {
                    val myConv = conv
                    val userMsg = ChatStore.Msg("user", text, ArrayList(pendingImages), System.currentTimeMillis())
                    myConv.messages.add(userMsg)
                    if (myConv.title == "新对话" && text.isNotEmpty()) myConv.title = text.take(24)
                    ChatStore.save(this, myConv)
                    pendingImages.clear(); refreshAttach(); inEt.setText("")
                    fire(myConv, text, userMsg.images, ChatEngine.roundsOf(myConv.messages.dropLast(1)))
                } else Toast.makeText(act, "正在生图，等这张完成再发", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(act, "先输入内容或添加图片", Toast.LENGTH_SHORT).show()
        }
    }

    // ── 图片来源 ──
    fun addImageFile(path: String) {
        val bmp = BitmapFactory.decodeFile(path) ?: return
        pendingImages.add(ChatStore.addImage(this, conv.id, bmp)); refreshAttach()
    }
    pickChatImage = {
        val names = arrayOf("最近一次生成的图片", "历史图片", "手机相册")
        AlertDialog.Builder(this).setTitle("添加图片").setItems(names) { _, k ->
            when (k) {
                0 -> lastFile?.takeIf { it.isFile }?.let { addImageFile(it.path) }
                    ?: Toast.makeText(this, "还没有生成过图片", Toast.LENGTH_SHORT).show()
                1 -> chatHistoryPickDialog { addImageFile(it) }
                2 -> {
                    // 相册选图：回调挂在 MainActivity 上，由 onActivityResult 触发
                    onChatImagePicked = { uri -> runCatching {
                        val bmp = BitmapFactory.decodeStream(contentResolver.openInputStream(uri))
                        if (bmp != null) { pendingImages.add(ChatStore.addImage(this, conv.id, bmp)); refreshAttach() }
                    } }
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), MainActivity.PICK_CHAT_IMG)
                }
            }
        }.setNegativeButton(tr(R.string.cancel), null).show()
    }
    inEt.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { tokHandler.removeCallbacksAndMessages(null); tokHandler.postDelayed({ tokenLine() }, 400) }
        override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, c2: Int) {}
        override fun onTextChanged(c: CharSequence?, a: Int, b: Int, c2: Int) {}
    })

    previewPreset = { tpl ->
        runCatching {
            val hist = ChatEngine.roundsOf(conv.messages)
            val msgs = ChatEngine.buildMessages(tpl, inEt.text.toString().trim(), hist, ChatStore.rounds(act), ChatStore.vars(act), emptyList(), false)
            msgs?.toString(2) ?: "预设 JSON 无效，无法预览。"
        }.getOrElse { "预览失败：" + (it.message ?: it.javaClass.simpleName) }
    }

    dlg.setOnDismissListener { onChatImagePicked = null }
    dlg.setContentView(root)
    dlg.window?.let { w ->   // 状态栏底色/图标随明暗模式（与主页一致）
        w.setStatusBarColor(if (Look.light) Look.bg else android.graphics.Color.BLACK)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val light = if (Look.light) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0
            w.decorView.windowInsetsController?.setSystemBarsAppearance(light, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        } else @Suppress("DEPRECATION") {
            w.decorView.systemUiVisibility = if (Look.light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        }
    }
    dlg.show()
    rebuild(); tokenLine()
}

/** 历史图片选择（给对话附件用）：最近 60 张，带缩略图 */
private fun MainActivity.chatHistoryPickDialog(onPick: (String) -> Unit) {
    var dlg: AlertDialog? = null
    dlg = AlertDialog.Builder(this).setTitle("选择历史图片").setView(ScrollView(this).apply {
        val box = LinearLayout(this@chatHistoryPickDialog).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), px(6), px(8), px(6)) }
        addView(box)
        val files = History.list(this@chatHistoryPickDialog).take(60)
        if (files.isEmpty()) box.addView(note("历史里还没有图片"))
        for (f in files) {
            val row = LinearLayout(this@chatHistoryPickDialog).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(4), 0, px(4)) }
            val iv = ImageView(this@chatHistoryPickDialog).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            row.addView(iv, LinearLayout.LayoutParams(px(52), px(52)))
            row.addView(TextView(this@chatHistoryPickDialog).apply {
                text = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(f.lastModified()))
                textSize = 13f; setTextColor(INK); setPadding(px(10), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            History.thumbAsync(f) { b -> if (b != null) iv.setImageBitmap(b) }
            row.setOnClickListener { onPick(f.path); dlg?.dismiss() }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }).setNegativeButton(tr(R.string.cancel), null).show()
    dlg.window?.setBackgroundDrawable(round(CARD, 20))
}

/** 预设效果预览：把当前会话 + 输入按这个预设展开后，实际发给模型的消息 */
private fun MainActivity.chatPresetPreview(title: String, text: String) {
    val tv = TextView(this).apply {
        this.text = text; typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(INK)
        setTextIsSelectable(true); setPadding(px(10), px(8), px(10), px(8))
    }
    AlertDialog.Builder(this).setTitle("预设预览 · $title")
        .setView(ScrollView(this).apply { addView(tv) })
        .setPositiveButton(tr(R.string.close), null).show()
        .also { it.window?.setBackgroundDrawable(round(CARD, 20)) }
}

/** 系统预设管理：点名称=选用；预览/编辑/删除竖排 */
internal fun MainActivity.chatPresetsDialog(after: () -> Unit, preview: (String) -> String = { "" }) {
    val act = this
    var d: AlertDialog? = null
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), px(8), px(10), px(4)) }
    fun fill() {
        box.removeAllViews()
        val cur = ChatStore.presetId(this)
        for (t in ChatStore.presets(this)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(3), 0, px(3)) }
            row.addView(TextView(this).apply {
                text = (if (t.id == cur) "✓ " else "") + t.name + "\n" + t.msgs.take(60).replace("\n", " ") + if (t.msgs.length > 60) "…" else ""
                textSize = 14f; setTextColor(if (t.id == cur) ACCENT else INK); setPadding(px(10), px(8), px(6), px(8))
                background = round(FIELD, 10)
                setOnClickListener { ChatStore.savePresets(act, ChatStore.presets(act), t.id); fill(); after() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            fun colBtn(label: String, red: Boolean = false, on: () -> Unit) {
                val b = chatSmallBtn(label, on).apply { if (red) setTextColor(Color.rgb(0xE5, 0x5B, 0x5B)) }
                col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (col.childCount > 0) topMargin = px(3) })
            }
            colBtn("预览") { chatPresetPreview(t.name, preview(t.msgs)) }
            colBtn("编辑") { chatPresetEditDialog(t.id) { fill(); after() } }
            colBtn("删", red = true) {
                AlertDialog.Builder(act).setTitle("删除预设")
                    .setMessage("确定删除「${t.name}」？删除后不可恢复。")
                    .setPositiveButton("删除") { _, _ ->
                        val list = ChatStore.presets(act).filterNot { it.id == t.id }.ifEmpty { listOf(ChatStore.Preset("default", "绘图助手", ChatStore.defaultPresetMsgs())) }
                        ChatStore.savePresets(act, list, if (ChatStore.presetId(act) == t.id) list.first().id else null); fill(); after()
                    }
                    .setNegativeButton(tr(R.string.cancel), null).show()
            }
            row.addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(4) })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
    fill()
    d = AlertDialog.Builder(this).setTitle("系统预设")
        .setView(ScrollView(this).apply { addView(column(box, button("新建预设") { chatPresetEditDialog(null) { fill(); after() } })) })
        .setNegativeButton(tr(R.string.close), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
}

private fun MainActivity.chatPresetEditDialog(id: String?, after: () -> Unit) {
    val act = this
    val old = id?.let { tid -> ChatStore.presets(act).firstOrNull { it.id == tid } }
    val nameEt = field(EditText(act).apply { setText(old?.name ?: ""); hint = "预设名称"; setSingleLine() })
    val jsonEt = field(EditText(act).apply {
        setText(old?.msgs?.takeIf { it.isNotEmpty() } ?: ChatStore.defaultPresetMsgs())
        hint = "OpenAI 兼容的 messages 模板（JSON 数组）"
        minLines = 10; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setTextSize(12f)
    })   // 高度跟随内容（不设 maxLines）：整个编辑页一起滚，框内不再单独滚动
    val err = note("", 11f)
    val d = AlertDialog.Builder(act).setTitle(if (old == null) "新建预设" else "编辑预设")
        .setView(ScrollView(act).apply { addView(column(
            note("名称", 12f), nameEt,
            note("messages 模板（JSON 数组；content 里可用 \$0 本次输入 / \$名字 变量；裸 \$1=上一轮、\$2[=N]=更早 N 轮，单独占一个元素位、前后逗号可有可无，会展开成真实的 user/assistant 消息流；字符串里的 \$1/\$2 仍按旧文本方式展开）", 12f).apply { setPadding(0, px(8), 0, 0) },
            jsonEt, err)) })
        .setPositiveButton("保存", null)   // 保存按钮点击行为在 show() 之后接管：格式错误时留在编辑页并提示
        .setNegativeButton(tr(R.string.cancel), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
    d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val name = nameEt.text.toString().trim().ifEmpty { "预设" }
        val txt = jsonEt.text.toString().trim()
        val tmsgs = runCatching { ChatEngine.parseTpl(txt) }.getOrNull()
        if (tmsgs == null || tmsgs.isEmpty()) {
            err.text = "模板无效：需要至少一条 {\"role\":\"…\",\"content\":\"…\"}；裸 \$1/\$2 单独放数组元素位（前后逗号可有可无）"
            Toast.makeText(act, "预设格式无效，已保留编辑内容，请修改后再保存", Toast.LENGTH_LONG).show()
            return@setOnClickListener
        }
        val list = ChatStore.presets(act).toMutableList()
        if (old == null) list.add(ChatStore.Preset(ChatStore.newId(), name, txt))
        else list.replaceAll { if (it.id == old.id) ChatStore.Preset(it.id, name, txt) else it }
        ChatStore.savePresets(act, list, old?.id ?: list.last().id)
        Toast.makeText(act, "预设已保存：$name", Toast.LENGTH_SHORT).show()
        d.dismiss()
        after()
    }
}

/** 全局 $ 变量管理 */
internal fun MainActivity.chatVarsDialog(after: () -> Unit) {
    val act = this
    var d: AlertDialog? = null
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), px(8), px(10), px(4)) }
    fun fill() {
        box.removeAllViews()
        val vars = ChatStore.vars(this)
        if (vars.isEmpty()) box.addView(note("还没有变量。变量在预设和输入里用 \$名字 或 \${名字} 引用。"))
        for ((k, v) in vars) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(3), 0, px(3)) }
            row.addView(TextView(this).apply {
                text = "\$$k = $v"; textSize = 14f; setTextColor(INK); setPadding(px(10), px(9), px(6), px(9))
                background = round(FIELD, 10); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { chatVarEditDialog(k, v) { fill(); after() } }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(chatSmallBtn("删") { val m = ChatStore.vars(act); m.remove(k); ChatStore.saveVars(act, m); fill(); after() }.apply { setTextColor(Color.rgb(0xE5, 0x5B, 0x5B)) })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
    fill()
    d = AlertDialog.Builder(this).setTitle("全局 \$ 变量")
        .setView(ScrollView(this).apply { addView(column(box, button("添加变量") { chatVarEditDialog("", "") { fill(); after() } })) })
        .setNegativeButton(tr(R.string.close), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
}

private fun MainActivity.chatVarEditDialog(key0: String, value0: String, after: () -> Unit) {
    val kEt = field(EditText(this).apply { setText(key0); hint = "变量名（字母/数字/下划线，或中文用 \${} 引用）"; setSingleLine() })
    val vEt = field(EditText(this).apply { setText(value0); hint = "值"; minLines = 2; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE })
    val d = AlertDialog.Builder(this).setTitle(if (key0.isEmpty()) "添加变量" else "编辑变量")
        .setView(ScrollView(this).apply { addView(column(note("名称", 12f), kEt, note("值", 12f).apply { setPadding(0, px(8), 0, 0) }, vEt)) })
        .setPositiveButton("保存") { _, _ ->
            val k = kEt.text.toString().trim().removePrefix("$")
            if (k.isNotEmpty()) { val m = ChatStore.vars(this); m[k] = vEt.text.toString(); ChatStore.saveVars(this, m) }
            after()
        }
        .setNegativeButton(tr(R.string.cancel), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
}

/** API 组合方案：把 地址+Key+模型 作为一个整体保存，点一下整套切换（方便换供应商/模型） */
private fun MainActivity.chatProfilesDialog(after: () -> Unit) {
    val act = this
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), px(8), px(10), px(4)) }
    fun fill() {
        box.removeAllViews()
        val curUrl = ChatStore.cloudUrl(this); val curKey = ChatStore.cloudKey(this); val curModel = ChatStore.cloudModel(this)
        val list = ChatStore.profiles(this)
        if (list.isEmpty()) box.addView(note("还没有方案。先在配置里把 API 地址 / Key / 模型设好，再点下面的「保存当前为方案」。").apply { setPadding(px(2), px(2), px(2), px(6)) })
        for (pf in list) {
            val active = pf.url == curUrl && pf.key == curKey && pf.model == curModel
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(3), 0, px(3)) }
            row.addView(TextView(this).apply {
                text = (if (active) "✓ " else "") + pf.name + "\n" + pf.model + " · " + pf.url
                textSize = 14f; setTextColor(if (active) ACCENT else INK); setPadding(px(10), px(8), px(6), px(8))
                background = round(FIELD, 10); maxLines = 3; ellipsize = TextUtils.TruncateAt.END
                setOnClickListener {
                    prefs.edit().putString("chat_url", pf.url).putString("chat_key", pf.key).putString("chat_model", pf.model).apply()
                    Toast.makeText(act, "已切换到「${pf.name}」", Toast.LENGTH_SHORT).show()
                    fill(); after()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(chatSmallBtn("删") {
                ChatStore.saveProfiles(act, ChatStore.profiles(act).filterNot { it.name == pf.name }); fill()
            }.apply { setTextColor(Color.rgb(0xE5, 0x5B, 0x5B)) })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        box.addView(button("保存当前为方案") {
            val sug = list.firstOrNull { it.url == curUrl && it.key == curKey && it.model == curModel }?.name ?: "方案${list.size + 1}"
            chatTextForm("方案名称（同名覆盖）", sug) { name ->
                val n = name.trim().ifEmpty { "方案${list.size + 1}" }
                val l = ChatStore.profiles(act).filterNot { it.name == n }.toMutableList()
                l.add(ChatStore.Profile(n, curUrl, curKey, curModel))
                ChatStore.saveProfiles(act, l)
                Toast.makeText(act, "已保存「$n」", Toast.LENGTH_SHORT).show()
                fill()
            }
        }.apply { setTextSize(13f) })
    }
    fill()
    val d = AlertDialog.Builder(this).setTitle("API 组合方案（地址 + Key + 模型）")
        .setView(ScrollView(this).apply { addView(box) })
        .setNegativeButton(tr(R.string.close), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
}

/** 拉取并选择对话模型（OpenAI 兼容 /models）；拉不到时可手动填写 */
private fun MainActivity.chatModelPickDialog(after: () -> Unit) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), px(8), px(10), px(4)) }
    val d = AlertDialog.Builder(this).setTitle("选择 LLM 模型")
        .setView(ScrollView(this).apply { addView(box) })
        .setNegativeButton(tr(R.string.close), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
    val cur = ChatStore.cloudModel(this)
    fun addBtn(label: String, on: () -> Unit) {
        box.addView(button(label) { on() }.apply { setTextSize(13f) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
    }
    var fetch: () -> Unit = {}
    fun fill(list: List<String>?) {
        box.removeAllViews()
        box.addView(note(if (list == null) "拉取失败：检查 API 地址 / Key / 网络（详情见日志）"
            else if (list.isEmpty()) "接口没有返回模型"
            else "点一个模型即可切换（共 ${list.size} 个）").apply { setPadding(px(2), px(2), px(2), px(6)) })
        for (m in list.orEmpty()) addBtn((if (m == cur) "✓ " else "") + m) {
            prefs.edit().putString("chat_model", m).apply(); d.dismiss(); after()
        }
        addBtn("手动填写模型名") {
            d.dismiss()
            chatTextForm("模型名", cur) { v -> prefs.edit().putString("chat_model", v.trim().ifEmpty { "gpt-4o-mini" }).apply(); after() }
        }
        addBtn("重新拉取") { box.removeAllViews(); box.addView(note("正在拉取模型列表…")); fetch() }
    }
    fetch = {
        Thread {
            val res = ChatEngine.fetchModels(this, Logs::add)
            runOnUiThread { if (d.isShowing) fill(res) }
        }.start()
    }
    box.addView(note("正在拉取模型列表…"))
    fetch()
}

/** 对话配置：独立的 LLM 配置 / 流式 / 视觉 / 温度 / max tokens / 默认轮数 / 标签名 / 会话保留数 / 变量 */
internal fun MainActivity.chatConfigDialog(after: () -> Unit) {
    val p = prefs
    var refresh: () -> Unit = {}   // 每项改完调用：重生成按钮行（标签里的「当前 X」跟着刷新），不再退出重进
    fun rows(): List<Pair<String, () -> Unit>> = listOf(
        "LLM API 地址（当前 ${ChatStore.cloudUrl(this)}）" to {
            chatTextForm("LLM API 地址（OpenAI 兼容，不含 /chat/completions）", ChatStore.cloudUrl(this)) { v -> p.edit().putString("chat_url", v.trim().trimEnd('/')).apply(); refresh() }
        },
        "LLM API Key（当前 ${if (ChatStore.cloudKey(this).isEmpty()) "未设置" else "已设置"})" to {
            chatTextForm("LLM API Key", ChatStore.cloudKey(this)) { v -> p.edit().putString("chat_key", v.trim()).apply(); refresh() }
        },
        "LLM 模型（当前 ${ChatStore.cloudModel(this)}）" to {
            chatModelPickDialog { refresh() }
        },
        "API 组合方案（${ChatStore.profiles(this).size} 套，地址+Key+模型一键切换）" to {
            chatProfilesDialog { refresh() }
        },
        "流式输出（当前 ${if (ChatStore.stream(this)) "开" else "关"}）" to {
            val v = ChatStore.stream(this)
            AlertDialog.Builder(this).setMessage("开启后模型回复逐字显示；关闭则等回复完整后一次显示。\n\n当前：" + (if (v) "开" else "关"))
                .setPositiveButton(if (v) "关闭" else "开启") { _, _ -> p.edit().putBoolean("chat_stream", !v).apply(); refresh() }
                .setNegativeButton(tr(R.string.cancel), null).show()
        },
        "额外 JSON 参数（当前 ${if (ChatStore.cloudExtra(this).isEmpty()) "无" else "已设置"})" to {
            chatMultiForm("额外 JSON 参数（会并入请求体）", ChatStore.cloudExtra(this),
                "示例：{\"top_p\":0.9,\"presence_penalty\":0.6,\"frequency_penalty\":0.3}\n\n这些键会并入请求体（不覆盖 model / messages / temperature / max_tokens / stream）；留空则不追加。") { v ->
                p.edit().putString("chat_extra", v.trim()).apply(); refresh()
            }
        },
        "对话温度（当前 %.1f）".format(ChatStore.temp(this)) to {
            chatNumForm("对话温度", ChatStore.temp(this).toString()) { v -> p.edit().putFloat("chat_temp", v.toFloatOrNull() ?: 0.8f).apply(); refresh() }
        },
        "最大 tokens（当前 ${ChatStore.maxTokens(this)}）" to {
            chatNumForm("最大 tokens", ChatStore.maxTokens(this).toString()) { v -> p.edit().putInt("chat_max", v.toIntOrNull() ?: 1024).apply(); refresh() }
        },
        "发送图片（视觉，需要模型支持）" to {
            val v = ChatStore.vision(this)
            AlertDialog.Builder(this).setMessage("开启后，消息里可以附图片，图片会随对话发送到上面配置的 LLM（无隐私保护）。\n\n当前：" + (if (v) "开" else "关"))
                .setPositiveButton(if (v) "关闭" else "开启") { _, _ -> p.edit().putBoolean("chat_vision", !v).apply(); refresh() }
                .setNegativeButton(tr(R.string.cancel), null).show()
        },
        "默认历史轮数（\$2 不带 =N 时，当前 ${ChatStore.rounds(this)}）" to {
            chatNumForm("默认历史轮数", ChatStore.rounds(this).toString()) { v -> p.edit().putInt("chat_rounds", (v.toIntOrNull() ?: 10).coerceIn(0, 99)).apply(); refresh() }
        },
        "会话保留数（当前 ${ChatStore.keepConvs(this)}）" to {
            chatNumForm("会话保留数", ChatStore.keepConvs(this).toString()) { v -> p.edit().putInt("chat_keep_convs", (v.toIntOrNull() ?: 5).coerceIn(1, 50)).apply(); ChatStore.trim(this, (v.toIntOrNull() ?: 5)); refresh() }
        },
        "生成卡片标签名（当前 ${ChatStore.tag(this)}）" to {
            chatTextForm("标签名", ChatStore.tag(this)) { v -> p.edit().putString("chat_tag", v.trim().removePrefix("<").removeSuffix(">").trim().ifEmpty { ChatStore.DEFAULT_TAG }).apply(); refresh() }
        },
        "全局 \$ 变量" to { chatVarsDialog { refresh() } },
    )
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), px(6), px(8), px(2)) }
    fun refill() {
        box.removeAllViews()
        for ((label, on) in rows()) box.addView(button(label) { on() }.apply {
            setTextSize(13f); minHeight = px(44); minimumHeight = px(44); setAllCaps(false)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(5) })
    }
    AlertDialog.Builder(this).setTitle("对话式生成 · 配置")
        .setView(ScrollView(this).apply { addView(box) })
        .setNegativeButton(tr(R.string.close), null).show().also {
            it.window?.setBackgroundDrawable(round(CARD, 20))
            refresh = { refill(); after() }
            refill()
        }
}

private fun MainActivity.chatNumForm(title: String, v: String, on: (String) -> Unit) = chatTextForm(title, v, on)
private fun MainActivity.chatMultiForm(title: String, v: String, hint: String?, on: (String) -> Unit) {
    val et = field(EditText(this).apply { setText(v); minLines = 4; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE })
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    if (hint != null) box.addView(note(hint, 11f).apply { setPadding(0, 0, 0, px(6)) })
    box.addView(et)
    AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton("保存") { _, _ -> on(et.text.toString().trim()) }
        .setNegativeButton(tr(R.string.cancel), null).show().also { it.window?.setBackgroundDrawable(round(CARD, 20)) }
}
private fun MainActivity.chatTextForm(title: String, v: String, on: (String) -> Unit) {
    val et = field(EditText(this).apply { setText(v); setSingleLine() })
    AlertDialog.Builder(this).setTitle(title).setView(et)
        .setPositiveButton("保存") { _, _ -> on(et.text.toString().trim()) }
        .setNegativeButton(tr(R.string.cancel), null).show().also { it.window?.setBackgroundDrawable(round(CARD, 20)) }
}

/** 会话记录：切换 / 删除 / 新建 */
internal fun MainActivity.chatRecordsDialog(onOpen: (ChatStore.Conv) -> Unit) {
    val act = this
    var d: AlertDialog? = null
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), px(8), px(10), px(4)) }
    fun fill() {
        box.removeAllViews()
        val cur = ChatStore.currentId(this)
        for (c in ChatStore.list(this)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(3), 0, px(3)) }
            row.addView(TextView(this).apply {
                text = (if (c.id == cur) "✓ " else "") + c.title + "\n${c.messages.size} 条 · " +
                    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(c.updated))
                textSize = 14f; setTextColor(if (c.id == cur) ACCENT else INK); setPadding(px(10), px(8), px(6), px(8))
                background = round(FIELD, 10)
                setOnClickListener { ChatStore.setCurrent(act, c.id); d?.dismiss(); onOpen(c) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(chatSmallBtn("删") { ChatStore.delete(act, c.id); fill() }.apply { setTextColor(Color.rgb(0xE5, 0x5B, 0x5B)) })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (box.childCount == 0) box.addView(note("还没有对话记录"))
    }
    fill()
    d = AlertDialog.Builder(this).setTitle("对话记录")
        .setView(ScrollView(this).apply { addView(column(box, button("新建对话") { d?.dismiss() })) })
        .setNegativeButton(tr(R.string.close), null).show()
    d.window?.setBackgroundDrawable(round(CARD, 20))
}

/** 对话页的生图：完全按主界面当前的模型与设置出图（含关键词模板展开、提示词比例、LoRA） */
internal fun MainActivity.chatGenerate(prompt: String): String? {
    if (running) return "已有生成任务在进行"
    if (loraModel == "yue") return "YuE2 是歌曲模型，不能对话生图"
    val model = models.installed(chip!!).firstOrNull { it.id == loraModel } ?: return "当前模型不可用"
    val styleRaw = prompt.trim()
    if (styleRaw.isEmpty()) return "提示词为空"
    val style = expandPromptFor(model.id, styleRaw)
    Safety.refuse(style, model.id, showsAdult())?.let { return it }
    var (w, h) = if (sizeW > 0 && sizeH > 0) sizeW to sizeH else sizeOf(model.id, prefs.getInt("ratio", 0))
    promptRatioSize(model.id, styleRaw, null)?.let { p -> w = p.first; h = p.second }
    if (model.id == "anima" && !AnimaGen.accepts(File(models.root, "anima_bundle"), w, h)) return "尺寸超出 Anima 的限制"
    val seed = System.nanoTime() and 0x7FFFFFFFFFFFL
    val steps = stepsUi.takeIf { it > 0 } ?: prefs.getInt(stepsKey(model.id), 8)
    generate(listOf(MainActivity.Job(style, steps, seed, w, h, model.id, loraList(model.id), raw = styleRaw)))
    return null
}
