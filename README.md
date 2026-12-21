> # 欢迎上游仓库 Pixfanthav/Metheus 随意使用、同步、搬运、修改并使用我的一切代码和功能

> # ⚠️ 这是 https://github.com/Pixfanthav/Metheus 的个人 fork，不是上游项目
>
> **本仓库所有核心功能、模型、推理引擎都来自上游 [Pixfanthav/Metheus](https://github.com/Pixfanthav/Metheus)。**
> 这里只针对个人自用的场景做了一些功能适配（对话式生成、本地 8081 接口、翻译增强、相册与预览、保活等），
> **没有考虑所有用户的使用体验，也不保证兼容所有机型。**
>
> **如果这个项目对你有帮助，请去上游仓库点 Star：**
> **https://github.com/Pixfanthav/Metheus**
>
> ---
>
> # The upstream repository Pixfanthav/Metheus is welcome to freely use, synchronize, port, modify, and incorporate any of my code and features.
> # ⚠️ This is a personal fork, not the upstream project
>
> **All the core features, models and the NPU engine come from upstream [Pixfanthav/Metheus](https://github.com/Pixfanthav/Metheus).**
> This fork only adapts a few things for the author's own use (chat-to-generate, a local 8081 API, extra translation options,
> album & preview, keep-alive). **It is not tuned for everybody and not tested on every phone.**
>
> **Please star the upstream repository:**
> **https://github.com/Pixfanthav/Metheus**

---

**中文** | [English](#english) | [한국어](README.ko.md)

<a id="zh"></a>

<h1 align="center"><img src="docs/icon.png" alt="" width="44" align="absmiddle" /> Metheus</h1>

Metheus 是一个在骁龙手机的 NPU 上运行图像生成模型的 Android 应用。模型可以按 fp16 原始权重直接运行，追求速度时也可以切换到 INT8。提示词和生成的图片永远不会离开手机。

本 fork 跟随上游 0.12.x 开发（版本号 0.12.0-hex.NN），从 [Releases](../../releases/latest) 下载最新 APK。

[**下载 APK**](../../releases/latest) · [**工作原理**](docs/HOW_IT_WORKS.md) · [**报告问题**](../../issues)

![Metheus 生成的图片](docs/showcase.jpg)

*以上图片全部由本应用生成，以 Krea 2 Turbo 为主，混有部分 Anima Turbo 与 FLUX.2 Klein。结果随提示词与设置而变化。*

## 本 fork 相比上游的增强

* **对话式生成**：接入任意 OpenAI 兼容的云端 LLM，回复里的 `<lora_img>` 卡片一键按主界面当前设置出图；支持流式输出、预设模板（$0/$1/$2 消息流）、联网搜索、API 组合方案（地址+Key+模型整套切换）。
* **相册与预览**：CLIP 自动分类（写实/动漫/3D/NSFW）+ 手动移入分组、收藏 ⭐ 与分组名小徽标、隐私相册（指纹/密码）；主页/历史/对话三方合一的单张预览（滑动换图、全屏缩放、完整生成信息）。
* **翻译增强**：OpenAI 兼容的云端翻译与本地 PLaMo 并存。
* **启动提速**：模型清单行文本索引，冷启动不再解析大 JSON。
* 其它细节修复与界面调整见 [CHANGES.md](CHANGES.md)。

## 功能

* 默认使用 fp16 原始权重；可切换 INT8（体积减半、更快）或 Q4。
* 最高 2048×2048 出图（fp16 的 Krea 2 最高 1536×1536；NPU 内存较小的手机最高 1408×1408）。
* Anima Turbo 默认 1.1，可选 1.0 与 1.2。
* .safetensors 与 .gguf 微调在手机上直接转换。
* LoRA（含 LoKr、DoRA）来自文件或 Civitai、Hugging Face 浏览器，运行时挂载（rank 最高 4096，SDXL 为 512）。
* txt2img、img2img、局部重绘（点选生成蒙版）、扩图、×2 放大，以及 FLUX.2 Klein 最多 3 张参考图的编辑。
* YuE2 可以按风格与歌词生成带人声的歌曲。
* 本地图片 API（127.0.0.1:8081）让 SillyTavern 等手机内的应用直接请求出图。
* 韩、日、中、俄提示词在手机本地翻译成英文，并推荐 Danbooru 标签。
* 模型下载完成后完全离线可用。无账号、无服务器。
* 应用支持英语、韩语、简繁中文、日语、俄语、西班牙语、葡萄牙语、德语、法语。

![应用界面](docs/screens.jpg)

## 模型

模型在应用内选择下载，下载前会显示体积。

|模型|擅长|许可|
|---|---|---|
|Krea 2 Turbo|写实、通用插画|Krea 2 Community License|
|Anima Turbo|动漫插画|CircleStone Non-Commercial License|
|SDXL Base 1.0|众多微调的底模|CreativeML Open RAIL++-M|
|FLUX.2 Klein 4B Turbo|参考图编辑|Apache 2.0|
|FLUX.2 Klein 9B Turbo|更精准的参考图编辑|FLUX Non-Commercial License|
|MOSS-Image Turbo|写实、动漫插画|Apache 2.0|
|Z-Image Turbo|写实|Apache 2.0|
|YuE2|带歌词的歌曲|CC BY-NC 4.0|

## 支持的手机

推荐 12 GB 以上内存的骁龙手机；8 GB 内存机型未经测试。图像模型运行在应用自研的 NPU 引擎 [Kengine](https://github.com/Pixfanthav/Kengine) 上，不依赖芯片厂商的 AI 运行时或 SDK。

骁龙 8 Gen 5 以 8 Elite Gen 5 相同的引擎提供试用支持。8s Gen 4 与 8s Gen 3 走 INT8 专用路径，支持 Anima、MOSS-Image、FLUX.2 Klein 与 Krea 2，Z-Image 最高 1408×1408 试用支持。7+ Gen 3 与 7 Gen 4 仅试用支持 Anima（7 Gen 4 走 INT8 专用路径）。这些芯片不提供 SDXL、放大与 YuE2；7+ Gen 3 与 7 Gen 4 也不提供 Z-Image。试用支持的芯片尚未在真机上确认，欢迎用「设置 → 发送日志」分享日志，无论是否成功出图。

独立的 Metheus-D 版本可在联发科天玑 9300/9400/9500 系列的 NPU 上运行 Anima Turbo 与 FLUX.2 Klein 4B Turbo（已在 9300+、9400+、9500 的 Galaxy 平板上验证），详见 [Metheus-D](README-D.md)。

据我们所知，Metheus 是截至 2026 年 12 月手机上最快的图像生成 Android 应用：同一芯片、同一模型/尺寸/步数下，比其他应用公开的成绩更快（[对比](docs/RELATED-WORK.md)）。

生成一张 1024×1024 的耗时：

**fp16**

|芯片|代表机型|Anima 10 步|Klein 4B 4 步|Klein 9B 4 步|MOSS 8 步|Krea 2 8 步|SDXL 25 步|
|---|---|---|---|---|---|---|---|
|骁龙 8 Elite Gen 5|Galaxy S26 Ultra 等|20.9 秒|16.2 秒|39.4 秒|43.4 秒|1 分 47.9 秒|1 分 12.2 秒|
|骁龙 8 Elite|Galaxy S25 系列 等|28.2 秒|22.1 秒|44.3 秒|1 分 0.0 秒||1 分 42 秒|
|骁龙 8 Gen 3|Galaxy S24 Ultra 等|34.6 秒|27.4 秒||1 分 19.4 秒|||
|骁龙 8 Gen 2|Galaxy S23 系列 等|40.8 秒|34.8 秒|1 分 12.0 秒|1 分 31.7 秒|3 分 27.4 秒|2 分 25 秒|

**INT8**

|芯片|代表机型|Anima 10 步|Klein 4B 4 步|Klein 9B 4 步|MOSS 8 步|Krea 2 8 步|Z-Image 8 步|
|---|---|---|---|---|---|---|---|
|骁龙 8 Elite Gen 5|Galaxy S26 Ultra 等|18.2 秒|11.8 秒|23.7 秒|30.4 秒|50.9 秒|33.0 秒|
|骁龙 8 Elite|Galaxy S25 系列 等|24.2 秒|15.6 秒|27.0 秒|41.2 秒||42.2 秒|
|骁龙 8 Gen 3|Galaxy S24 Ultra 等|25.1 秒|18.1 秒||49.3 秒||50.3 秒|
|骁龙 8 Gen 2|Galaxy S23 系列 等|32.9 秒|24.6 秒|44.7 秒|1 分 4.9 秒|1 分 54.0 秒||

空白为未测项。发热会变慢。SDXL 仅 fp16。Z-Image 的文本编码器只有 Q8 一档，按此测得。

YuE2 歌曲越长耗时越多。骁龙 8 Gen 2（Galaxy S23 Ultra）、32 步、Q8：

|歌曲时长|耗时|
|---|---|
|1 分钟|6 分 35 秒|
|2 分 07 秒|17 分 51 秒|
|2 分 25 秒|22 分 58 秒|
|2 分 57 秒|38 分 48 秒|

## 开始使用

1. 下载 [APK](../../releases/latest) 并安装。
2. 打开应用，选择语言并同意模型许可。
3. 选择要下载的模型。每个模型几 GB 到几十 GB，建议连 Wi-Fi 并插着充电器。
4. 输入提示词，点生成。

## 内容过滤

按模型许可要求内置了内容过滤。成年用户可在设置中关闭模糊。

## 出问题的时候

* 「设置 → 发送日志」会生成包含设备信息与耗时记录的文件，其中不含提示词。可发到 [Issues](../../issues)。
* 如果图片坏掉，先打开「设置 → 诊断日志」，再生成同一张图并再次发送日志，日志会显示模型哪一段出错。
* 生成期间应用保持亮屏。自己锁屏后应用会被挪到慢核，速度下降。
* 手机过热或电量低于 20% 时会变慢。

## 致谢

Metheus 基于以下模型与工具构建。完整清单与许可全文见 `app/src/main/assets/` 下的 `NOTICE.txt`、`*_LICENSE.txt` 与 `THIRD_PARTY.txt`。

* [Krea 2 Turbo](https://krea.ai/krea-2-licensing)，Krea.ai
* [Anima](https://huggingface.co/circlestone-labs/Anima)，CircleStone Labs（基于 NVIDIA Cosmos）
* [SDXL 1.0](https://huggingface.co/stabilityai/stable-diffusion-xl-base-1.0)，Stability AI / 文本编码器：CLIP（OpenAI）、OpenCLIP（LAION）/ fp16 VAE 修正：Ollin Boer Bohan
* [FLUX.2 Klein](https://huggingface.co/black-forest-labs)，Black Forest Labs
* [MOSS-Image](https://huggingface.co/OpenMOSS-Team)，OpenMOSS Team / [HaDeS MOSS Turbo](https://github.com/Devildonia/HaDeS-MOSS-Suite)，HaDeS
* [Z-Image](https://huggingface.co/Tongyi-MAI/Z-Image-Turbo)，Tongyi-MAI / VAE：[FLUX.1 autoencoder](https://huggingface.co/black-forest-labs/FLUX.1-schnell)，Black Forest Labs
* [YuE2](https://huggingface.co/m-a-p)，M-A-P
* 文本编码器：[Qwen3、Qwen3-VL、Qwen3.5](https://huggingface.co/Qwen)，Alibaba Cloud / VAE：[Qwen-Image VAE](https://huggingface.co/Qwen/Qwen-Image)，Alibaba Cloud
* [PLaMo 3 Translate](https://huggingface.co/pfnet/plamo-3-translate-0.8b-GGUF)，Preferred Networks (Built with PLaMo) / [EmbeddingGemma 2](https://huggingface.co/onnx-community/embeddinggemma-2-ONNX)，Google / 标签表：[danbooru_wikis_full](https://huggingface.co/datasets/deepghs/danbooru_wikis_full)，deepghs
* [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN)，Xintao Wang / [nsfw_image_detection](https://huggingface.co/Falconsai/nsfw_image_detection)，Falconsai / [MobileSAM](https://github.com/ChaoningZhang/MobileSAM)，Qualcomm AI Hub 导出版
* [ComfyUI](https://github.com/comfyanonymous/ComfyUI)：采样器与噪声调度代码
* [llama.cpp / ggml](https://github.com/ggml-org/llama.cpp)、[yue2.cpp](https://github.com/ServeurpersoCom/yue2.cpp)、[ONNX Runtime](https://github.com/microsoft/onnxruntime)

## 构建

见 [docs/BUILDING.md](docs/BUILDING.md)。NPU 引擎在独立仓库 [Kengine](https://github.com/Pixfanthav/Kengine) 开发。

## 许可

应用遵循 GPL-3.0（`LICENSE`、`LICENSE.NOTE.md`）。各模型另有自己的许可，全文在 `app/src/main/assets/` 的 `NOTICE.txt` 与 `*_LICENSE.txt`。Anima、FLUX.2 Klein 9B 与 YuE2 仅限非商业用途。Metheus 是独立项目，与上述模型的制作方无关。

Snapdragon 是 Qualcomm Incorporated 的商标。Metheus 与 Qualcomm 无关联、未获其认可。MediaTek 与 Dimensity 是 MediaTek Inc. 的商标。Metheus 与 MediaTek 无关联、未获其认可。

开发过程中使用了 AI。

---

<a id="english"></a>

**English** | [中文](#zh) | [한국어](README.ko.md)

<h1 align="center"><img src="docs/icon.png" alt="" width="44" align="absmiddle" /> Metheus</h1>

Metheus is an Android app that runs image generation models on the NPU of Snapdragon phones. It can run the image models with their fp16 weights as they are, or in INT8 when you want them faster. Prompts and generated images are never sent outside the phone.

This fork tracks upstream 0.12.x (versionName 0.12.0-hex.NN); grab the latest APK from [Releases](../../releases/latest).

[**Download the APK**](../../releases/latest) · [**How it works**](docs/HOW_IT_WORKS.md) · [**Report a problem**](../../issues)

![Images made with Metheus](docs/showcase.jpg)

*All images generated with this app. Mostly Krea 2 Turbo, with some Anima Turbo and FLUX.2 Klein images mixed in. Results vary with the prompt and the settings.*

## Fork additions

* **Chat to generate**: any OpenAI-compatible cloud LLM turns `<lora_img>` cards in the reply into pictures with the app's current settings; streaming, preset templates ($0/$1/$2 message flows), web search, and saved API profiles (URL + key + model switched together).
* **Album & preview**: CLIP auto-classification (photo/anime/3D/NSFW) with manual grouping, favorite star and group badges, a private album (fingerprint/PIN), and one single-image preview shared by the main screen, the album and the chat.
* Cloud translation (OpenAI-compatible) next to the on-device one; faster cold starts via a manifest index; see [CHANGES.md](CHANGES.md) for the full list.

## Features

* The original fp16 weights are the default; INT8 (half the size, faster) or Q4 are there to switch to.
* Pictures up to 2048×2048 (Krea 2 in fp16 up to 1536×1536; phones with less NPU memory up to 1408×1408).
* Anima Turbo comes in 1.1 by default, with 1.0 and 1.2 to choose from.
* .safetensors and .gguf fine-tunes are converted on the phone.
* LoRAs (LoKr and DoRA included) come from a file or the Civitai and Hugging Face browsers, and are applied at run time (rank up to 4096, 512 for SDXL).
* txt2img, img2img, inpainting (a tap picks a thing for the mask), outpainting, ×2 upscale, and FLUX.2 Klein editing with up to 3 reference images.
* YuE2 makes songs with vocals from a style and lyrics.
* A local picture API (127.0.0.1:8081) lets SillyTavern and other apps on the phone ask for pictures.
* Korean, Japanese, Chinese and Russian prompts are translated to English on the phone, and Danbooru tags are suggested.
* After the models are downloaded, the app works without internet. No account, no server.
* The app is available in English, Korean, Simplified and Traditional Chinese, Japanese, Russian, Spanish, Portuguese, German and French.

![The app](docs/screens.jpg)

## Models

You choose the models to download inside the app, and it shows the size before downloading.

|Model|Good for|License|
|---|---|---|
|Krea 2 Turbo|photorealism, general illustration|Krea 2 Community License|
|Anima Turbo|anime illustration|CircleStone Non-Commercial License|
|SDXL Base 1.0|the base of many fine-tunes|CreativeML Open RAIL++-M|
|FLUX.2 Klein 4B Turbo|editing with reference images|Apache 2.0|
|FLUX.2 Klein 9B Turbo|more accurate editing with reference images|FLUX Non-Commercial License|
|MOSS-Image Turbo|photorealism, anime illustration|Apache 2.0|
|Z-Image Turbo|photorealism|Apache 2.0|
|YuE2|songs with lyrics|CC BY-NC 4.0|

## Supported phones

A Snapdragon phone with 12 GB of RAM or more is recommended; phones with 8 GB have not been tested. The image models run on the app's own NPU engine, [Kengine](https://github.com/Pixfanthav/Kengine), without a chip maker's AI runtime or SDK.

Snapdragon 8 Gen 5 phones have trial support on the same engine as the 8 Elite Gen 5. 8s Gen 4 and 8s Gen 3 phones are supported on an INT8-only path for Anima, MOSS-Image, FLUX.2 Klein and Krea 2, and have trial support for Z-Image up to 1408×1408. 7+ Gen 3 and 7 Gen 4 phones have trial support for Anima only, 7 Gen 4 on the INT8-only path. SDXL, the upscaler and YuE2 are not offered on these chips, and Z-Image is not offered on 7+ Gen 3 and 7 Gen 4. The trial chips have not been confirmed on a real phone yet. If you try one, please share the log with Settings → Send the log, whether or not an image was generated.

Metheus-D, a separate edition, runs Anima Turbo and FLUX.2 Klein 4B Turbo on the NPU of MediaTek Dimensity 9300 series, 9400 series and 9500 series devices (checked on Galaxy tablets with the 9300+, 9400+ and 9500). It is a technical demonstration: see [Metheus-D](README-D.md).

As far as we know, Metheus is the fastest Android app for generating images on a phone as of December 2026: for the same model, size and steps on the same chip, it is faster than the times other apps publish ([comparison](docs/RELATED-WORK.md)).

Time for one 1024×1024 image:

**fp16**

|Chip|Example phones|Anima, 10 steps|Klein 4B, 4 steps|Klein 9B, 4 steps|MOSS, 8 steps|Krea 2, 8 steps|SDXL, 25 steps|
|---|---|---|---|---|---|---|---|
|Snapdragon 8 Elite Gen 5|Galaxy S26 Ultra etc.|20.9 s|16.2 s|39.4 s|43.4 s|1 min 47.9 s|1 min 12.2 s|
|Snapdragon 8 Elite|Galaxy S25 series etc.|28.2 s|22.1 s|44.3 s|1 min 0.0 s||1 min 42 s|
|Snapdragon 8 Gen 3|Galaxy S24 Ultra etc.|34.6 s|27.4 s||1 min 19.4 s|||
|Snapdragon 8 Gen 2|Galaxy S23 series etc.|40.8 s|34.8 s|1 min 12.0 s|1 min 31.7 s|3 min 27.4 s|2 min 25 s|

**INT8**

|Chip|Example phones|Anima, 10 steps|Klein 4B, 4 steps|Klein 9B, 4 steps|MOSS, 8 steps|Krea 2, 8 steps|Z-Image, 8 steps|
|---|---|---|---|---|---|---|---|
|Snapdragon 8 Elite Gen 5|Galaxy S26 Ultra etc.|18.2 s|11.8 s|23.7 s|30.4 s|50.9 s|33.0 s|
|Snapdragon 8 Elite|Galaxy S25 series etc.|24.2 s|15.6 s|27.0 s|41.2 s||42.2 s|
|Snapdragon 8 Gen 3|Galaxy S24 Ultra etc.|25.1 s|18.1 s||49.3 s||50.3 s|
|Snapdragon 8 Gen 2|Galaxy S23 series etc.|32.9 s|24.6 s|44.7 s|1 min 4.9 s|1 min 54.0 s||

Blank cells were not measured. Heat can make it slower. SDXL is fp16 only. Z-Image was measured with its text encoder in Q8, the only form it comes in.

YuE2 takes much longer for a longer song. Times on a Snapdragon 8 Gen 2 (Galaxy S23 Ultra), 32 steps, Q8:

|Song length|Time|
|---|---|
|1 min|6 min 35 s|
|2 min 7 s|17 min 51 s|
|2 min 25 s|22 min 58 s|
|2 min 57 s|38 min 48 s|

## Getting started

1. Download the [APK](../../releases/latest) and install it.
1. Open the app, pick a language and agree to the model licenses.
1. Choose the models to download. Each model is several GB to tens of GB, so it is best to connect to Wi-Fi and plug in a charger.
1. Type a prompt and press Generate.

## Content filter

A content filter is included, as the model licenses require. Adults can turn off the blur in Settings.

## When something goes wrong

* Settings → Send the log creates a file with the device information and the timings. Your prompt is not in it. Post the file in [Issues](../../issues).
* If images come out broken, turn on Settings → Diagnosis log, generate the same image once more, then Send the log. The log then shows which part of the model went wrong.
* The app keeps the screen on while it generates. If you lock the phone yourself, the app is moved to the slow cores and gets slower.
* If the phone is hot or the battery is below 20 %, it runs slower.

## Credits

Metheus is built on these models and tools. The full list and the complete license texts are in `NOTICE.txt`, `*_LICENSE.txt` and `THIRD_PARTY.txt` in `app/src/main/assets/`.

* [Krea 2 Turbo](https://krea.ai/krea-2-licensing), Krea.ai
* [Anima](https://huggingface.co/circlestone-labs/Anima), CircleStone Labs (built on NVIDIA Cosmos)
* [SDXL 1.0](https://huggingface.co/stabilityai/stable-diffusion-xl-base-1.0), Stability AI / text encoders: CLIP (OpenAI), OpenCLIP (LAION) / fp16 VAE fix: Ollin Boer Bohan
* [FLUX.2 Klein](https://huggingface.co/black-forest-labs), Black Forest Labs
* [MOSS-Image](https://huggingface.co/OpenMOSS-Team), OpenMOSS Team / [HaDeS MOSS Turbo](https://github.com/Devildonia/HaDeS-MOSS-Suite), HaDeS
* [Z-Image](https://huggingface.co/Tongyi-MAI/Z-Image-Turbo), Tongyi-MAI / VAE: [FLUX.1 autoencoder](https://huggingface.co/black-forest-labs/FLUX.1-schnell), Black Forest Labs
* [YuE2](https://huggingface.co/m-a-p), M-A-P
* Text encoders: [Qwen3, Qwen3-VL, Qwen3.5](https://huggingface.co/Qwen), Alibaba Cloud / VAE: [Qwen-Image VAE](https://huggingface.co/Qwen/Qwen-Image), Alibaba Cloud
* [PLaMo 3 Translate](https://huggingface.co/pfnet/plamo-3-translate-0.8b-GGUF), Preferred Networks (Built with PLaMo) / [EmbeddingGemma 2](https://huggingface.co/onnx-community/embeddinggemma-2-ONNX), Google / tag list: [danbooru_wikis_full](https://huggingface.co/datasets/deepghs/danbooru_wikis_full), deepghs
* [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN), Xintao Wang / [nsfw_image_detection](https://huggingface.co/Falconsai/nsfw_image_detection), Falconsai / [MobileSAM](https://github.com/ChaoningZhang/MobileSAM), in Qualcomm AI Hub's export
* [ComfyUI](https://github.com/comfyanonymous/ComfyUI): sampler and noise schedule code
* [llama.cpp / ggml](https://github.com/ggml-org/llama.cpp), [yue2.cpp](https://github.com/ServeurpersoCom/yue2.cpp), [ONNX Runtime](https://github.com/microsoft/onnxruntime)

## Build

See [docs/BUILDING.md](docs/BUILDING.md). The NPU engine is developed in a separate repository, [Kengine](https://github.com/Pixfanthav/Kengine).

## License

The app is under the GPL-3.0 license (`LICENSE`, `LICENSE.NOTE.md`). Each model has its own license; the full texts are in `NOTICE.txt` and `*_LICENSE.txt` in `app/src/main/assets/`. Anima, FLUX.2 Klein 9B and YuE2 may be used for non-commercial purposes only. Metheus is an independent project, not made or endorsed by the makers of the models above.

Snapdragon is a trademark of Qualcomm Incorporated. Metheus is not affiliated with Qualcomm and is not endorsed by Qualcomm. MediaTek and Dimensity are trademarks of MediaTek Inc. Metheus is not affiliated with MediaTek and is not endorsed by MediaTek.

AI was used during development.
