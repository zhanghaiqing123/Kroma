# Changes in this fork

## v0.13.1-hex.42

- **同步上游 v0.13.1**（fc1cd7e：8 文件 +79/-55）：Krea 2 大缓冲移出应用堆（长提示词/多 LoRA/大图不再 OOM 闪退）；Mage-Flow 在 INT8-only 芯片（8s Gen 3/4）出白线花图的修复；改文本的 Krea LoRA 全部上 NPU 计算（长提示词+多个此类 LoRA 的准备时间大减）。
- **修尺寸标签不更新**：上游 0.13.0 重构 refresh() 时把 `sizeTv.text` 的回写丢了——切宽高比/动滑块前"宽高比"旁的具体分辨率一直空白。已按 hex.40 行为补回（值变化才写，避免重排）。
- **预览页按钮全面分段化**：成图工具条（0.13.0 Tools.kt 动作）与底部操作栏（复制/收藏/保存/分享/用设置/移入/删除）都做成与主页同款的分段按钮组，关闭按钮与按钮组同宽对齐。
- **修删除不同步**：主页删除（图片操作组或预览页）删历史文件后，映射表缺失时 removeShotForHistory 直接放弃——主页缓存与会话图残留。改为按历史路径与缓存路径双重匹配，两种形态都同步移除并跳相邻。
- 收藏按钮文字随状态即时切换（已收藏 ↔ 收藏）；预览页两排按钮组间距 3px。
- **修删除不同步（第二层根因）**：多选删除逻辑按机主要求调整（手动多选不再跳过收藏；全选不选中收藏图片，收藏分类下例外）的同时，发现删除后会话列表条目残留的第二层根因——上一轮修复漏了 `shots.removeAt(i)`。补回；showShot 对解码失败的坏条目自动移除并跳相邻，不再卡空位。
- **主页删除/历史删除全面单副本化**：deliver 生成的图以历史文件为主页直接显示对象（Pictures 中转份立即删除，不再保留两份拷贝）——历史/主页/预览三处删除从此精确同步，不存在"另一份"。
- 主页：删除按钮移入图片操作组并同步历史相册；收藏按钮即时回字；图片跳转按钮加呼吸灯（绿色低频闪烁=有新图，点图片/生成后变灰）；生成中解除历史相册进入禁用；生成完成后 toast+不再自动滚动。
- 参数卡顺序微调：seed 行移到 LoRA 按钮下；img2img/编辑/起始图/张数/预设/四构图/读图移入"拓展"折叠卡。
- 生成中按钮文字改为"图片生成中"+动态省略号（1-3 点循环）。
- **修保存按钮永远已保存**：统一储存后 pending 恒空，旧判断让保存按钮永远显示"已保存"且禁用。改为有图即可保存（直接导出到系统相册/Music/Kroma）。
- **修删除收藏图误触**：主页删除按钮删除收藏图时弹窗确认。
- **修按钮被图片顶动**：主页图片高度封顶（屏高 45%），宽高比变化时操作按钮位置保持稳定。
- **修耗时不同步**：预览页耗时从 GenStats.seconds 读取——计时点在 meta 构建时，不含 deliver 后处理与文件写入时间，比主页 toast 少几秒。修复：toast 计算完整周期后写入历史 meta（total_s），预览页优先读 total_s——两处数字完全一致。
- **耗时微调**：预览页耗时统一秒（不再分分钟）；阶段组成加入放大耗时（upscale_s，常驻放大开时）；主页 toast 的"图片已生成 · X.Xs"含完整周期（含放大）；生成过程中各阶段完成时状态行实时显示该阶段耗时（编码完成/DiT 完成/VAE 完成）。
- **沉底按钮区微调**：独立按钮组（与传统模式完全解耦）；行距/高度缩至 2/3（27px、11f 字体）；分页行置顶（‹ 上一张 · N/N · 下一张 ›）；分类按钮并入放大行且显示当前分类名（双向同步主页下拉）；向上弹出分类列表；翻页后主图自动居中（picDockCenter）；左右滑动翻页灵敏度 px(60)→px(36)；折叠头"图片操作"（翻译卡式）。
- **修常驻放大残留**：常驻放大开时，原图 Pictures 中转份（filesDir/pictures/kroma_*.png）从未删除——重启后 reloadPictures 把它读回主页，看起来"又冒出来了"。已放大前删除中转份。
- **修模型导入弹窗假死**：streamed/classic 两条路径的进度从不进弹窗、完成/失败/停止也从不关闭弹窗（jobProgress 全仓无 dismiss 调用点）——弹窗永远停在初始文案，看起来像卡死（实际转换在后台正常完成）。修复：下载 MB 与转换块进度实时喂入弹窗（进度条+块网格+文案）、完成/失败/停止一律关闭弹窗、停止点击立即显示“正在停止…”、初始文案按路径区分（流式=“边下载边转换…”，本地=“正在把模型复制到 App 目录…”，本地导入实为 fd 直通 kconv stdin、并无复制）。
- **修删除后会话列表残留**：上一轮修复漏了 `shots.removeAt(i)`（条目未从会话列表移除）——计数不更新、翻页碰到已删缓存卡空位。已补回；showShot 对解码失败的坏条目自动移除并跳相邻，不再卡死。
- **成图工具条移植进单张预览页**（0.13.0 Tools.kt 动作，分段按钮组样式，插在信息与操作栏之间）：外扩（选目标比例）/ 重绘（预设后进蒙版）/ img2img / Mage 编辑 / 加图 / 移除（可转画笔）/ 用作参考——按当前手机装了的模型自动显隐（缺编辑模型时引导进扩展模式下载）；动作预设主界面的模式/尺寸/起始图后关闭预览，由生成按钮执行；`startModel/editModel/toolSet/toolSize` 改 internal 供复用。manifest.idx v2 索引按机主决定不做（冷启动一次 ~300ms 可接受）。
- APK：`Kroma-0.13.1-hex.42-arm64.apk`（versionCode 1342，sha256 `591fb898…d7676`）
## v0.13.0-hex.41

- **同步上游 v0.13.0**（单提交 004814c：99 文件 +4108/-417，engine 子模块 8a2de2d→721b7ec）：Mage-Flow 图像编辑（1–3 参考图+指令）、MOSS-Image 起始图/局部重绘/外扩/SnapRef 角色参考、长提示词（按尺寸）、成图缺文件自动补、Scout 四构图、重绘裁剪拼回、微调流式转换（StreamModel）、主题对话框（图标/强调色/浅色）、法德西提示词翻译、ComfyUI INT8/单文件导入、编码缓存（EncKeep）、8s/7 Gen 4 attention 精度、Klein LoRA rank>64/SDXL rank>512/Z-Image 2048 内存等修复。**翻译模块按机主决定未同步**（保留我们的云端翻译卡）。
- **合并取舍**：Models 整取上游（清单支持 packs2/fmt/extra/added；**manifest.idx 快索引本轮随之下线**——冷启动回到逐次解析 692→761KB 约 300ms，v2 索引列入后续任务）；8081 保持我们自研 ApiServer（上游 LocalApi 未启用）；我们的对话生成/相册徽标/预览三态/隐私相册/CLIP 分类/常驻放大/每模型步数尺寸记忆/API 每张采样器全部保留。
- **合并后按机主实测回调**：翻译卡加回主界面；垃圾桶从生成区移到保存/分享一排；提示词与负面框的撤销/重做（undoRow）移除；上游"固定提示词"功能整体移除（foldBox/withFixed/fixed_prompt 元数据）；"分辨率和"滑块+开关加回锁定比例下方；设置页移除"外观"入口、保留 0.13.0"主题"；trashBtn 创建顺序修复（先建后引，修启动崩溃）。
- **新增诊断**：Models.installed() 为空时精确记录缺失/尺寸不符的文件（路径、清单要求、盘上实际）——0.13.0 清单（version 3，761KB）刷新后首次启动会提示补下载缺失文件。
- **机主微调（合并后第二轮）**：主页图片下方按钮改为两组分段按钮组（与对话页顶部同款）——①保存/收藏/分享/删除 ②×2 放大/常驻放大/用作起始图；收藏与删除直接走历史相册（historyTwin 为准，双向同步、删除后自动跳相邻）；主页"快捷分类"下拉接通真功能（AlbumClassify 写进历史文件，与相册页同步）；生成行加回"提示词/图片"跳转按钮（hex.40 底栏遗珠）；"分辨率和"三件套归位到锁定比例下方（尺寸滑块紧跟其后，锁定时变 64 档位选择）；垃圾桶从生成区移除（上游 trash 函数休眠）；"已内置加速"改名"自带提速（已合并加速 LoRA）"；新增 **SoC 频率 · 功耗监控**（状态行右侧，生成按钮行内）：频率=各大核 scaling_cur_freq 取最大（3.30GHz 这类数值，降频直接可见；devfreq 节点被 ROM 对应用锁死，CPU 节点可用）；功耗=电池电流×电压（sysfs 优先、广播兜底，ROM 不给电流就不显示，不出 0.0W 假数据）。
- 参数卡顺序微调：尺寸滑块紧跟锁定比例（高度滑块常显，锁定时也是 64 档位选择器）、分辨率和组其后；张数/预设/四构图/从图片读取移到"添加起始图片"之后；生成行三按钮等高、宽度 1/4·1/4·2/4。
- APK：`Kroma-0.13.0-hex.41-arm64.apk`（versionCode 1341，sha256 `6b38923cbed5bae0211d71f4f9fc7c13a9b240bb8d1fd42b6f396f1c8776be4d`）
## v0.12.0-hex.40

- **8081 出图"画完一张就不画了"修复（定位：vivo 系统清理）**：用户日志实锤——`recent exits` 里 24h 内 5 次 `[FORCE STOP] stop ... due to single-cleaner`（vivo 清理器杀进程，stopped 状态下任何东西都拉不活）；且本次会话在同一 pid 内出现 `启动：基础初始化`（Activity 被系统回收后重建），第 5 张画完 26 秒内 Activity 即被回收，之后的请求被 `"not running"` 秒拒。
- **API 自愈（根治 Activity 回收形态）**：/generate 到达而 `MainActivity.instance == null` 时，自动以 NEW_TASK 拉回 MainActivity（App 已申请悬浮窗权限，后台启动不受 Android 10+ 限制），最多等 6 秒；拉不回来才报错，报错文案含引导（打开 App / 允许显示在其它应用上层）。
- **全链路日志（补观测短板）**：/generate 到达、busy 拒绝（含 running/api 状态）、bad request、空提示词、任务开始（模型/尺寸/步数）、完成（ok/失败原因）、accept 循环退出——全部写进 App 日志；"没收到请求"与"服务器死了"从此可区分。
- **脚本自愈（v7.9.1）**：/generate 加 60 秒响应头看门狗（App 被清理/冻结时 headers 永远不到，立刻断开不再无限挂起）；网络类失败（not running / Failed to fetch / aborted 等）弹提示「Metheus 没有响应（可能被系统清理），请点开 App」并 30 秒后自动重试一次；SSE 长读不受看门狗影响（响应头一到即撤销）。
- **端到端实测（本机）**：/generate 全流程通过（progress→complete，jpeg+阶段耗时）；生成中 /status 正确显示 `busy:true / generating:true`；划卡杀进程形态下脚本会得到明确提示。

## v0.12.0-hex.39

- **徽标再淡化**：相册缩略图右上角徽标的底色透明度 105→48、文字 215→160，更不显眼。
- **仓库更名与主页重做**：GitHub 仓库 Kroma → **Metheus**；README.md 重写为「中文（默认）+ English」双语（同步上游最新内容，清掉全部 Kroma 残留），顶部保留 fork 声明，另加「本 fork 相比上游的增强」段；README.ko.md 同步上游并清理残留。

## v0.12.0-hex.38

- **相册缩略图小徽标**：收藏的图片右上角极小 ⭐；已分组的图片右上角极小分组名（写实/动漫/3D/NSFW）；两者都有则「3D⭐」。徽标 8sp 半透明底、贴边显示，尽量不影响图片预览；两者都没有不显示。
- **修复「移入分组后要切换分组页才恢复正常」**：相册网格增量刷新只比对列表首尾，而移入分组不改长度、只改中间项的**路径**——旧路径仍绑在缩略图点击上，点开就是空预览（无图无信息只有按钮）。改为逐项比对公共前缀，路径变化即整体重绑。
- **预览页操作不再自动退出**（主页/历史/对话式同一路径）：
  - 收藏：就地切换并提示「已收藏 / 已取消收藏」，按钮态同步，预览不关。
  - 移入分组：移完**重指到新路径**（原代码移完直接关预览，且隐私标记写在旧路径上会残留孤儿 json——已修），提示「已移入「3D」」等，预览不关。
  - 删除：切到**相邻一张**继续预览（列表空了才关），提示「已删除，已切换到相邻图片」。
  - 所有操作均有成功/失败提示；预览中打开已不存在的图会明确显示「图片不存在」而不是留白。多选批量移入的隐私标记同样改写在新路径上。
- **对话式生成·联网搜索**：输入行新增「联网」开关（开时高亮「联网·开」，随记忆保留）。开启后发送/重新生成时自动用本次输入搜索（DuckDuckGo Lite，无 key 无 SDK，正则解析标题/链接/摘要取前 5 条），搜索结果作为参考资料附进本次输入发给模型，并提示引用注明来源；搜索失败按无搜索继续并提示。
- **额外 JSON 参数给示例**：编辑弹窗内附示例与说明（不覆盖 model/messages/temperature/max_tokens/stream）。
- **配置改完即时刷新**：配置页每项保存后重生成按钮行，标签里的「当前 X」立刻更新，不用退出重进。
- **预设编辑格式错误不再静默退出**：保存按钮改为接管式校验——格式无效时留在编辑页、编辑内容保留，弹提示说明原因；保存成功也有提示。

## v0.12.0-hex.37

- **修预览分享按钮报错（根因：FileProvider 路径配置）**：历史相册/对话生成点开预览后的「分享」抛 "Failed to find configured root that contains /data/data/dev.kroma.open.hex/…"——`share_paths.xml` 只配了 `cache-path`，而历史图片在 `filesDir/history`，FileProvider 找不到匹配 root。新增 `files-path` + external 各路径 + `root-path` 兜底（任意路径都能分享）；相册多选打包的 ZIP 本来就在 cache 目录、不受影响。
- **对话式生成「重新生成」**：最后一条 AI 回复的三点菜单（气泡长按同款）新增「重新生成」——去掉这条回复，用它前面的最后一条用户消息重发（上下文历史不变）；发送逻辑抽成共用的 `fire()`，普通发送与重新生成走同一条请求/流式/追加回复路径。
- **预设删除二次确认**：预设列表的「删」先弹确认框（显示预设名，删除后不可恢复），确认才删；删的是当前预设时自动切到列表第一个。
- **API 组合方案（地址+Key+模型一键切换）**：配置页新增「API 组合方案」入口——把当前 API 地址 / Key / 模型整套保存为命名方案，点方案名即整套应用（✓ 标记当前生效的一套），同名覆盖、「删」移除；存 `chat_profiles`（JSON 数组，kroma prefs），方便多供应商/多模型快速切换。

## v0.12.0-hex.33 ~ hex.36

- **浅色模式预览页顶部白条（根因定位，hex.36 修复）**：
  - 根因：预览对话框用的是全屏主题，窗口不铺到状态栏区域，那一条露出的是后面 Activity 的窗口底色——浅色主题=白（#F4F5F7），暗色主题=#16171B（近黑，所以之前暗色看不出来）。之前试的 FLAG_FULLSCREEN / setDecorFitsSystemWindows / insetsController.hide / 状态栏染色都只作用于对话框窗口本身，改不到露出来的 Activity 底。
  - 修复：预览对话框改用与对话页**完全相同的路径**（对话页是之前唯一两种模式都正常的页面）——非全屏主题 `Theme_Material_NoActionBar` + 代码直接设状态栏黑 + 内容 `fitsSystemWindows` 下移；旧的一堆实验性窗口操作全部删掉（`previewSystemBars` 现在只有设色/底色/图标外观三件事）。
  - 同时补上 hex.33 的主题切换立即重建（外观单选框此前不 recreate，切换后系统栏和页面颜色要等重启才刷新）。
- **启动变慢（hex.36 修复，日志实测定位）**：
  - 报告里冷启动 335–1351 ms，其中 manifest.json（692 KB）org.json 解析占 378–585 ms（热时 31–41 ms），每次冷启动都在主线程 `route() → ready() → installed()` 里解析一遍。
  - 新增 `manifest.idx` 行文本索引（packs/base/sets，按 manifest 的 lastModified+length 校验、随其更新自动作废）：manifest 解析成功时写出，之后冷启动直接读索引，不再解析 692 KB JSON；`installed/offered/baseFiles/allFilesOf/versions/hasEdit/formats/teFormats` 全部走索引优先。

## v0.12.0-hex.30 ~ hex.32

- **修预览闪退（hex.31）**：hex.30 用的 `insetsController.hide()` 在部分 ROM 的未挂载窗口上会崩溃；移除，改用 `FLAG_FULLSCREEN`（旧系统直接隐藏状态栏）。
- **顶部白色空白根治（hex.32）**：这台 ROM 无视主题里的状态栏色、把状态栏画成白色（暗色模式下尤其突兀）。改为代码直接设置系统栏底色：**暗色模式全 App 统一纯黑（主页/历史相册/所有页面），浅色模式跟随页面背景**；图片预览两个模式都是纯黑顶。
- **预览与主页/历史/对话三方同步（hex.30）**：
  - 主页点结果图 → 解析**历史孪生文件**后打开预览（能滑到其它图、信息齐全）；预览里删除 → `History.delete` 钩子自动同步删掉主页会话缓存并刷新会话图；收藏/删除双向一致。
  - 对话生成卡片点图 → 预览里删除后回到卡片**立刻清空图片**；历史相册删掉的图重进对话也不会再显示。
- **信息去重（hex.31）**：去掉重复的「阶段/蒸馏对」段；「总时长」独立成「耗时」一行，阶段行只列编码 / tokens / refiner / DiT / VAE，电池温度并入该块。
- **移除主页「全部保存」按钮**：用处小且容易误触（单张「保存」不变）。

## v0.12.0-hex.29

- **预览体系合一（主页预览并入历史单张预览）**：
  - 主页点结果图 → 历史单张预览（同一套页面：底部操作栏含**分享**与**用此设置**，后者把这张图的模型/提示词/尺寸/步数/LoRA 读回主界面；老图无元数据时自动隐藏）。`openViewer` 删除，`Viewer.kt` 只保留 `ZoomView`。
  - 历史单张预览里点图片 → **纯全屏缩放**（双指缩放、单指拖动、双击 1x/3x），不带信息栏；关闭一层即回预览，不再有双层信息展示。
  - 历史预览信息栏补齐主页预览的信息：采样器+调度器+CFG、蒸馏对、**生成耗时、各阶段用时（编码/refiner/DiT/VAE/tokens）、生成期间电池温度变化**。
  - 预览窗口底色染成纯黑（消除顶部与黑底不搭的浅色空白条）。

## v0.12.0-hex.28

- **对话生成的图片预览换成历史单张预览**：生成卡片的图片点击后打开的是历史页同款的单张预览（左右滑动换图 + 底部操作栏：复制提示词 / 收藏 / 保存到相册 / 移入分类 / 删除），替代此前只有关闭的简易预览。
- **历史单张预览新增放大查看**：预览页里点图片 → 全屏 `ZoomView`（与主页结果预览同款：双指缩放、单指拖动、双击切换 1x/3x，点一下显示/隐藏信息栏，信息与主页一致）。
- 清理：hex.23 引入的对话专用简易放大预览（`openPicturePreview`）已由上述两处取代并移除。

## v0.12.0-hex.27

- **编辑弹窗滚动重构（整页滚动）**：预设编辑 / 临时提示词 / 消息编辑 / 变量值 / 额外 JSON 五处全部改为「编辑框完整长开（不设 maxLines 上限，跟随内容）+ 整个弹窗一页 ScrollView 滚动」，框内不再单独滚动。实测设备上 EditText 框内拖动滚动无效——这是 hex.24/25/26 一系列"划不动 / 滑动跳回"的根因；hex.26（未发布）曾把编辑框钉死 10 行让框内滚，同样无效，已由本版替代。
- 对话页输入框的 fling 惯性保留（其余编辑弹窗不再使用 flingBoost，随页面系统滚动）。
- **新增文档**：`docs/对话式生成-预设编写指南.md`（$ 变量与裸 $1/$2 消息流、默认预设逐段解析、宽松格式、七个实战示例、排查表）。

## v0.12.0-hex.25

- **修 hex.24 回归：默认预设报"预设 JSON 无效"**：重写宽松模板解析时，字符串的**闭合引号忘了写回**（`c == '"'` 分支丢了 `cur.append(c)`），所有模板每个字符串都缺一个引号 → 全部解析失败。已修复；新默认预设、旧版默认（字符串内 $2=10）、用户粘贴格式（裸 $2=8、尾逗号、`<\/lora_img>`）三种形状均验证可解析。
- **修预设编辑"轻轻一滑就上下乱跳"**：fling 惯性的滚动范围未夹紧（±100 万像素），滑出内容区后被光标/重绘拽回造成跳动。现在按文本实际可滚动范围（layout 高度 - 可视高度）夹紧，内容不满一屏时不滑。

## v0.12.0-hex.24

- **对话页微调（完工版）**：
  - **保留系统状态栏**：对话页改为非全屏主题，顶部不再留一块空白，直接显示系统通知状态栏（底色/图标随明暗模式）。
  - **修复流式输出的 null 串**：部分中转站/推理模型在 delta 里发 `"content": null`，旧解析把 null 拼成文本；现在只拼接真正的字符串增量。
  - **$1 / $2 升级为真实消息流**：预设模板里裸的 `$1`、`$2[=N]`（单独占一个数组元素位、前后逗号可有可无）发送时展开成真实的 user/assistant 交替消息（$1=最新一轮，$2=更早 N 轮；空回复只发 user 侧）；字符串里的 `$1/$2` 仍按旧文本方式展开（旧预设兼容）。
  - **默认预设同步更新**：`[规则 system → "以下是历史对话记录：" system → $2 → "以下是最新一轮对话记录：" system → $1 → "$0" user]`；老版默认预设自动升级一次（自己改过内容的不动）。
  - **宽松 JSON 兼容**：预设编辑器容忍字符串里的真实换行/Tab（等价 \n/\t）、尾逗号、裸 $1/$2，不必手写转义。
  - 预设列表 预览/编辑/删除 三个竖排按钮间距略微增大。
  - Token 估算与预设预览都按新消息流计算（展开后的真实 messages）。
- 本版本起恢复同步 GitHub（hex.22 / hex.23 为仅本地版本，改动一并包含在 hex.24 提交里）。

## v0.12.0-hex.23

- **对话页打磨（18 项）**：
  - 标题「对话式生成」独占一行、不换行；顶部内边距收紧，减少空白。
  - 顶部「新对话/记录/预设/配置/关闭」与底部「图片/发送」改成主页提示词模板同款的分段按钮组（圆角底 + 细分隔线）。
  - LLM 模型改为自动拉取：配置页点模型 → 后台 GET `{LLM地址}/models` 拉列表选择；拉取失败可手动填写。
  - 对话配置新增「流式输出」开关；开启后用 SSE 逐字显示回复（`cloudChatStream`），关闭仍为整段返回。
  - 输入框滑动惯性大幅增强（自定义 fling，松手后继续滑行）；预设 JSON 编辑器同样增强。输入框最大高度 6 行 → 12 行。
  - 模型输出期间禁用发送按钮；等待/输出/失败状态在状态行提示。
  - 生图卡片进度条与状态行直接镜像主页的 `bar` / `statusTv`（显示“编码中… / 第 n 步”等，尽量与主页一致）。
  - 生成结果不再显示缩略图：卡片内直接显示原始分辨率大图（仅色深降到 RGB_565 省内存），点击用与主页相同的 `ZoomView` 放大预览（双指缩放、拖动、双击、信息面板）。
  - 生成图片不另存：在历史图片的 json 里写 `chat_card` 标记（会话 id + 消息时间 + 卡片序号），重进对话时从历史按标记找回来；生图落历史时会自动消费待处理标记，退出对话后完成也能保留。
  - 双击生成卡片的提示词可临时修改（仅本次生成使用，不改对话记录）。
  - 消息长按或点气泡右下角「⋯」可编辑 / 删除 / 复制文本（用户与模型消息都支持）。
  - 预设列表新增「预览」：按当前会话与输入展开该预设，查看真正会发给模型的 messages JSON；编辑 / 删除按钮改为竖排，不再挤在一行。
  - Token 统计继续按当前预设展开后的内容计算（`$0/$1/$2`、变量与本次输入一并计入），换了预设/配置后会刷新。
  - 修复对话页相册选图回调未挂到 `MainActivity.onChatImagePicked` 的问题（此前相册选择不会加入附件）。
- 本版本按约定只做本地更新日志，不同步 GitHub。

## v0.12.0-hex.22

- **修复合集（对话式生成的首轮反馈）**：
  - **模型检测失效**：下载页后台刷新模型清单后，上游新清单（MobileSAM 进入 base、Anima 1.2 成为主集）让按大小严格比对的 `missing()` 把整套已装模型判成"未安装"。本地优先修正：安装判定改为**文件在且非空即算**（下载落盘时已做过哈希校验），base 里只硬性要求 VAE 与分词器（SAM / 内容过滤器缺失不拦截，PointSelect 本就有回退）；下载页的下载规划仍按严格大小比对（想更新版本时依旧能下）。
  - **预设改为 messages 模板（高级模式）**：预设 = OpenAI 兼容的 JSON 数组（role/content），不再做成统一的 system+user；默认预设按指定内容内置（规则 + `$2=10` 历史段 + `$1` 段 + `$0` 用户段）；旧格式（单一 system 文本）自动迁移。
  - **$1 / $2 的对话标记**：轮次文本统一为 `[user] …` / `[assistant] …`。
  - **LLM 配置独立**：对话页拥有自己的 API 地址 / Key / 模型 / 额外 JSON（不再与翻译模块的云端配置共用，避免混淆）；温度与最大 tokens 本就独立。
- 本版本按约定只做本地更新日志，不同步 GitHub。

## v0.12.0-hex.21

- **对话式生成**（新入口，主页顶栏「对话」）：一个接云端 LLM 的聊天页。
  - **LLM 配置**：直接共用翻译模块的云端设置（Base URL / Key / 模型 / 额外 JSON）；对话温度与最大 tokens 独立设置。
  - **系统预设**：多套可新建/编辑/删除/选用；发送时作为 system 消息。
  - **$ 变量**：`$0`=本次用户输入，`$1`=上一轮完整对话，`$2`=更早的历史（`$2` 用默认轮数，`$2=8` 带 8 轮，`$2=0` 不带）；`$名字` / `${名字}` 为全局变量（可在页内管理）；`$$`=字面 $；未定义原样保留；单次扫描不递归。**是否带历史完全由 $2 决定**（不再自动携带）。
  - **生成卡片**：助手回复里 `<lora_img>…</lora_img>`（标签名可配）渲染成卡片，点「生成」按**主界面当前模型与设置**出图（含关键词模板展开、提示词比例识别），卡片内进度条，完成后显示缩略图。
  - **图片附件**（需在配置里开「发送图片（视觉）」，软件不做模型能力判断）：来源 = 最近一次生成的图片 / 历史图片 / 手机相册；压缩为 JPEG 随对话发送（OpenAI content 数组格式）。
  - **Token 估算**：输入时防抖显示「≈N tokens」（Qwen 分词器估算，图片每张约按 300 计）。
  - **会话**：本地 JSON 存储，默认保留最近 5 个（可配 1–50）；新建/切换/删除；消息长按复制全文；输入框下方显示估算。
- 依赖：云端对话走 OpenAI 兼容的 `/chat/completions`；视觉图片以 base64 data URL 发送。

## v0.12.0-hex.20

- **History album**: the multi-select "ZIP" button is now **Save** — it exports the selected pictures to the phone's gallery (`Pictures/Kroma`), same path as the single-picture Save, and says how many were saved. (Sharing still zips.)
- **Single-picture preview**: swipe left/right to go to the next / previous picture in the current filtered list (the info, favourite state and actions follow the picture shown); the bottom Close button is a little taller.
- **Loading**: scrolling near the bottom loads the next 60 pictures automatically (the "load more" footer can still be tapped).
- **Model filter**: the Model chip now lists each model family with its specific models nested below it (fine-tunes and built-in models, no separate sub-page); the model family / model currently in use in the app come first.
- **Smother album scrolling**: thumbnails are decoded on 3 low-priority threads instead of one, the memory cache is sized in bytes (about 1/8 of the heap), the next row's thumbnails are prefetched while binding, appending pages uses item-range inserts instead of a full rebind, and a cell keeps its bitmap when re-bound to the same file.

## v0.12.0-hex.19

- **Prompt ratio recognition**: a new "Resolution sum" slider (1024–4096, in 64s) and a "Follow the ratio in the prompt" switch below the size sliders. When the switch is on and the prompt (the user's own text, not the keyword-expanded one) holds a whitelisted ratio (1:1, 1:2, 2:1, 2:3, 3:2, 3:4, 4:3, 4:5, 5:4, 9:16, 16:9, 21:9, 9:21, written with `:`, `：` or `比`, spaces allowed), that picture is made in that shape: the width and the height are multiples of 64, the ratio comes first, the resolution sum only guides the size (the sum may differ by up to 128). The last valid ratio in the prompt wins; numbers outside the whitelist (times like 12:30, dates) are ignored. The result is used for that one picture only and never written into the saved ratio settings, and it goes through the model's own limits (fitArea/sizeCap, SDXL's sdxlFit, Anima's token budget).
- **8081 API**: the request may carry `resolution_sum` (1024–4096, a multiple of 64; validated on the app side again); with the app's switch on, a ratio in the prompt wins over the request's `aspect_ratio`, which in turn wins over the app's own ratio setting. With the switch off, nothing changes.
- The local generation script (v7.9) has the matching "resolution sum" slider and a switch; when the switch is on it sends `resolution_sum`, when off it sends nothing.
- The computed width and height never exceed 2048 per side (the size sliders' limit and the engine's): a large resolution sum is scaled down keeping the ratio, so the picture is still made. Its header version marker now matches its version again.

## v0.12.0-hex.18

- **8081 API**: `/generate` accepts optional `format:"jpeg"` (complete event carries an App-encoded JPEG base64, about a tenth of the raw-RGB payload, with `"img":"jpeg"`; the default stays raw RGB), optional `aspect_ratio:"w:h"` (the App's own ratio presets for the seven common ones, long side 1344 for the rest) and optional `sampler`/`scheduler` (written into the model's advanced settings, same as the node graph: effective with extended mode on, model defaults otherwise; turbo samplers are MOSS-only). The complete event now also carries the stage times the picture info shows (`app_seconds`, `text_encoder_s`, `refiner_s`, `dit_s`, `vae_s`, `prompt_tokens`), `generation_time_ms` is measured to the moment the picture is written (no engine cleanup, no poll offset), and the progress poll runs at 200 ms.

## v0.12.0-hex.17

- **MOSS LoRA import fixed**: the first import of a MOSS LoRA whose name contains "step" failed with "Only the original thread that created a view hierarchy can touch its views" whenever the extended drawer's refill callback was registered — the auto sampler switch (euler/normal) refreshed UI from the import's background thread, the exception was caught as a conversion failure and the freshly converted folder deleted. The refill now runs on the main thread. A failed conversion of a pending ("to convert") entry also deleted the entry together with its raw file; the raw file is now put back with its pending flag, so the entry stays and can simply be retried, and the pending flag / raw file are only cleared when the conversion really succeeded.

## v0.12.0-hex.16

- **Prompt template row**: now a single segmented group (template name 50 %, Configure 25 %, Inject 25 %) with one rounded background and thin dividers; shorter (32 dp) and the name is centred; the two side segments are narrower.
- **Prompt length counter**: counts the prompt after keyword expansion (when a keyword will be injected, the shown length is the replaced text's length).
- Also includes the 0.12.0-hex.15 work below (Metheus 0.12.0 sync, Metheus-Qing name, local prompt templates and the usage tweaks).

## v0.12.0-hex.15

Metheus 0.12.0 sync, local-first: the fork keeps its own features and only adds upstream's new ones (as agreed item by item). The app is now **Metheus-Qing** (upstream's Metheus plus our own mark); the package stays `dev.kroma.open.hex` and media folders stay `Pictures/Kroma` / `Music/Kroma`.

- **From upstream 0.12.0**: Z-Image Turbo with LoRA support; Anima 1.0/1.2 versions; larger canvases (Krea up to 2048² depending on format/RAM/VTCM, Anima up to 2048², general 2048², Z-Image sizes); Klein edit/img2img modes, start-image crop, long-press preview and "keep only the changed part"; Krea 2 editing (code left off as upstream ships it); mask point-select with MobileSAM (colour fill fallback) and two-finger zoom; YuE steps 4–32; new chip support (7 Gen 4, 8s Gen 3/4 out of beta); remaining-time fix; GenService start/stop race fix; translator quote protection; integer LoRA tensor dtypes; INT8 from low-bit files.
- **Engine**: native libraries from the upstream 0.12.0 APK (libkengine, libkconv, the four NPU skeleton libs) with the new JNI (step profiler, MOSS refiner on the DSP, Krea text fusion on the DSP, grounded text encoding, Krea edit, any-size VAE decode); the fork's engine keep-warm, block reserve and QTE progress stay.
- **Kept local (not replaced)**: the 8081 API (ApiServer/ApiService/ApiOverlay, always on), History/private album/auto-classification, bottom bar and prompt scrolling, closable import progress + pending conversion, manual translation card (no auto-translate), light/dark Look theme, per-model memory, LoRA templates, custom size sliders, custom download source, upscale-always, adult-switch behaviour, GenStats. Upstream's Album/Pictures/Folders/LocalApi/DownloadCtl/dock/settings rewrite were not adopted.
- **Local prompt templates** replace the fixed prompt (which is gone entirely): per model type (anima/moss/krea/klein/klein9/zimage/sdxl/yue, stored separately in `prompt_tpl_<series>`), each template has a header prompt, a footer prompt and up to three keywords (header / footer / total). The row over the prompt box chooses the template, opens the manager (Use / Edit / Copy / Delete, plus the global auto-injection switch) and injects the chosen template manually (header in front, footer at the end, each part skipped only when the box really contains it and its fingerprint was recorded from that template). On send, every keyword of every template of the model type is replaced in one non-recursive pass (longest first); the prompt box itself is not changed. Save checks: unique names, keywords unique within the type and within the template, no keyword containing another, case-sensitive, trimmed. Metadata keeps `prompt` (expanded) and `prompt_raw` (as typed); "use these settings" prefers `prompt_raw`. The UI send, the 8081 API and the node graph all use the same expansion; presets keep the raw text.
- **UI polish**: title Metheus-Qing smaller (single line), settings is a ⚙ button, history button a little smaller; seed (+ Fix button), picture count/presets and "read from a picture" moved below the LoRAs; the template row is compact and sits close over the prompt box; keywords inside the prompt box are highlighted in the generate-button accent colour; the prompt length is no longer a hard limit (the coloured counter stays); the battery floor for a run is 5% (was 15%).
- **LAN access** for the local API (Settings → port): the same toggle as upstream's api_lan; with it on the server listens on 0.0.0.0 (warning shown first) and `/status` reports `lan`.
- The picture information now keeps the full model name (version, NPU, weight format) plus a model-family line and the fine-tune name, instead of reducing the model to its family.
- The local API's `app` field is now `Metheus-Qing`.
- Fixed-prompt metadata written by older pictures is ignored; history pictures still restore their prompt as before (prompt_raw → prompt_original → prompt).

## v0.11.2-hex.14

- **LoRA templates** (LoRA page → "LoRA templates"): save a combination of LoRAs with its own weights, per model kind (all Anima models share their templates, all MOSS-Image models theirs, ...). A template stores only its own copy: renaming it, adding/removing a LoRA, changing a weight or deleting the template never touches the LoRA files or the LoRAs in use, and the same LoRA can sit in several templates with different weights. A LoRA that is missing (or still pending conversion) is shown grey, kept in the template, and skipped when deploying.
- **Deploy** a template (asked each time): **replace** the mounted LoRAs (step accelerator LoRAs are kept) or **add** them to what is mounted (a LoRA in both takes the template's weight). Only LoRAs that exist are mounted; the prompt's trigger words follow as with a manual mount/unmount. **Unmount** takes only that template's LoRAs off again (step accelerators untouched) and keeps the template. Templates deployed by adding are marked deployed separately; a replace deploy clears the other marks.
- The current LoRAs can be saved as a template; LoRAs are added to a template from the model's list (step accelerators are never offered).
- Dark mode: the LoRA template pages and dialogs (and the LoRA list / online LoRA browser) now follow the app's own colours instead of the platform's white button strip and teal OK; the v31 theme copy got the accent colours it was missing.

## v0.11.2-hex.12

- **Prompt box scrolling, reworked**: past 18 lines the box scrolls inside itself, at the same 1:1 sensitivity as the page scroll, with a long inertial tail. Swiping no longer opens the keyboard (a flick only scrolls, a tap opens it), the caret lands exactly on the word that was tapped, text selection needs a 700 ms hold (a tap leaves it), and focusing only keeps the tapped line in view instead of pushing the whole 18-line box onto the screen - so the model row is no longer pinned and the bottom lines are no longer hidden behind the Generate button or the keyboard.
- **Model / LoRA import progress dialog**: it can be closed (the download keeps going and the progress moves to the notification bar). A finished online download is stored as a dimmed "pending conversion" entry; tap it to convert. Importing asks once more before converting to a format.
- **Per-model memory**: steps, canvas (ratio/size) and LoRA strengths are remembered per model and restored on switch; "Reset" in the advanced settings restores that model's defaults.
- The engine block reserve slider now shows its real 1000-4000 MB range.
- History: deleting a picture also removes its cache file and the pending copy; a bulk delete skips favourited pictures.
- MOSS defaults are now turbo4 / simple / 4 steps.
- Dark mode: dialog buttons use the theme accent, and switching between light and dark no longer leaves a bright system bar behind.

## v0.11.0-hex.43

- **History scrolling fixed**: thumbnails decode through a single low-priority queue instead of one thread per cell (the first entry and every filter change used to spawn 60 decoders at once); RGB_565 halves the thumbnail memory; cache widened to 240.
- **Engine keep-warm** (Settings, off by default): a low-priority thread re-touches the non-resident block files every 30 s so the page cache holds them; after idle a 1024² run no longer falls back to cold flash reads. Note the DSP's 32-bit address space caps resident blocks at ~22 for 1024² regardless of the reserve slider — that limit is hardware.

## v0.11.0-hex.42

- Fixed the screen jumping while dragging the size sliders with a picture on screen (fixed-width size label, no relayout when the computed size is unchanged).

## v0.11.0-hex.41

- **All NSFW checks tied to the adult switch**: with it on, the post-generation classifier, the minor-word prompt refusal and the album classifier are all skipped (before, a minor-word prompt still paid the classifier).
- Turning the adult switch **on** asks for the fingerprint/PIN (same flow as the private album); turning it off does not.
- **Engine block reserve slider** (1500–4000 MB, default 3500 = upstream): how much memory to leave before keeping engine blocks resident. Lower = more blocks resident = faster steps, at the cost of free memory.
- `History.save` reuses the PNG that `keep()` already compressed instead of compressing the same bitmap again (~0.5–1 s per picture).

## v0.11.0-hex.40

- The preview's separate "move to private" button is gone (the move dialog covers it); multi-select's button is now **Move to** with a dialog: private / photorealistic / anime / 3D / NSFW / uncategorized — to fix the automatic classification in bulk.

## v0.11.0-hex.39

- **The local API reads the live steps from the slider** (it used to read the saved prefs, which only update when a picture is generated in the app — the API kept the old value until then). `/props` too.

## v0.11.0-hex.38

- **Album NSFW threshold**: a slider in Settings (5-95 %, default 50 %) controls the NSFW decision when classifying the album. The filter at generation time keeps its own fixed threshold.

## v0.11.0-hex.37

- **Album classification folders fixed**: categorized pictures move into `history/写实`, `history/动漫`, `history/3D`, `history/NSFW` (an earlier build wrongly used the model directory). Pictures misplaced there are moved back into the history automatically when the history page opens.
- The history list cache notices files moving between the category folders.

## v0.11.0-hex.36

- **Private album**: fingerprint first, PIN as a fallback; every entry into the private album asks again (no "verified for this session" state).
- Changing the PIN verifies the old one first; setting a PIN shows it in plain text and asks twice against typos.
- **NSFW switches**: "ask before the NSFW category" and "NSFW pictures only in the NSFW category". Turning either *off* asks for fingerprint/PIN; turning them on does not.

## v0.11.0-hex.35

- Fixed a crash when opening the history (index out of bounds while painting the category chips).

## v0.11.0-hex.34

- **Album classification**: CLIP zero-shot recognition of photorealistic / anime / 3D, NSFW by the app's own detector; categories go into the picture's metadata and can be moved into category folders in one tap. The CLIP image encoder (~83 MB) is downloaded on demand; the text embeddings (3x512 floats) ship in the assets.
- Manual "set category" in the picture preview; category filter chips in the history (all / 写实 / 动漫 / 3D / NSFW / uncategorized).
- Same-family model switches (MOSS to MOSS, Anima to Anima, ...) keep the current steps instead of resetting them.

## v0.11.0-hex.33

- Fixed steps accumulating on every model switch (4-8-12...) and the empty history grid (adapter not attached).

## v0.11.0-hex.32

- The history grid is a RecyclerView now: item recycling, no full-screen flicker on multi-select/delete, paged at 60 with a "load more" button.

## v0.11.0-hex.31

- The model picker filters by model family (MOSS-Image / Anima / Krea 2 ...) and the history carries a `model_id` so old and new records both group correctly.

## v0.11.0-hex.30

- **History performance**: thumbnails are decoded downsampled in the background (240 px target, LruCache), the list is paged (60 per page, "Load more"); multi-select no longer rebuilds the grid on every tap (only the tapped cell's background and the count change).
- **Share**: multi-select share and ZIP both pack the selection into a ZIP and send it through the system chooser (`ACTION_SEND_MULTIPLE` often doesn't open on ColorOS).

## v0.11.0-hex.29

- **MOSS LoRA import fixed**: `MOSS_KEY` now accepts kohya's underscore keys as well as ComfyUI's dotted ones:
  - `layers.0.proj.q` / `diffusion_model.layers.0.proj.q` / `transformer.layers.0.proj.q` (ComfyUI)
  - `lora_unet_layers_0_proj_q` (kohya, e.g. `Mossrank16.safetensors`)
  The model-kind detection uses the same regex, so such a file is now classified as MOSS instead of failing with `unsupported LoRA format`.
- When no key matches, the log now prints the first keys of the file (`lora: no key matched; first keys: …`).

## v0.11.0-hex.28

- Always-2× upscale: the original picture is no longer written to the history (only the upscaled one; falls back to the original if upscaling fails).
- Upscaled pictures carry `upscaled_from_w/h`; both the main preview and the history show "original resolution" and "upscaled resolution".
- Model picker dialogs use a themed title (visible in the light theme).

## v0.11.0-hex.27

- The upscale button is split into **Once** and **Always 2×**; with Always on, every generated picture is upscaled and only the upscaled one is returned (API included).
- Light theme: model picker text is readable.

## v0.11.0-hex.26

- Hy-MT3 output cleanup: trailing `[end of text]`, `</td>`, `</startoftext>` and any other `<…>` tokens are stripped.

## v0.11.0-hex.25

- Hy-MT3 prompt templates (`$1` = the text from the box), with the default "pure translation" system prompt so the model does not continue the input as an opening sentence.

## v0.11.0-hex.23

- Hy-MT3 download: `Range` resume, retries (backoff), source fallback, longer timeouts.

## v0.11.0-hex.22

- Model import: the picked file is copied into the app's private storage before conversion. Passing `/proc/<pid>/fd/<n>` to the converter child process is denied by SELinux on Android (`EACCES`), which made every import fail after ~1 s.

## v0.11.0-hex.21

- First public build of this fork: local 8081 API, translation card, keep-alive, history, light theme.
