# 本地 8081 接口使用说明

> 适用于本 fork（`dev.kroma.open.hex`）。上游 Kroma 没有这个接口。
> [English summary at the bottom](#english-summary)

App 启动后会在本机回环地址开一个 HTTP 服务：

```
http://127.0.0.1:8081
```

- 只绑定 `127.0.0.1`，局域网/外网访问不到；
- 默认端口 **8081**，可在 **设置 → 接口端口** 修改（1024–65535，保存后自动重启服务）；
- 生成复用 App 的生成流程，参数没给时用 App 当前设置。

## 1. 前提

1. App 至少打开过一次（接口依赖主界面实例）；
2. 进程活着——App 在后台可以，但被划掉/系统回收后接口会返回 `Kroma is not running`；
3. 建议打开 **设置 → 用 1×1 小窗保活**，避免 ColorOS 等系统把进程冻住；
4. 8081 没有被别的 App 占用（例如 Local Dream），被占时在设置里换端口。

## 2. 端点

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/`、`/status` | 状态 JSON |
| GET | `/props` | App 当前参数 |
| POST | `/generate` | 生图，SSE 流式返回 |
| GET | `/last.png` | 上一张生成结果（PNG 原图） |
| OPTIONS | 任意 | 204 + CORS 头 |

### `/status`

```json
{
  "status": "ok",
  "app": "Metheus-Qing",
  "version": "0.12.0-hex.19",
  "port": 8081,
  "lan": false,
  "activity": true,
  "busy": false,
  "generating": false
}
```

### `/props`

```json
{
  "model": "anima",
  "steps": 10,
  "width": 1024,
  "height": 1024
}
```

## 3. `POST /generate`

请求体（JSON）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `prompt` | string | 必填 |
| `steps` | int | 不传/0 用 App 当前值 |
| `seed` | long | 不传随机 |
| `width` + `height` | int | 同时给才生效；不传用 App 当前尺寸 |
| `size` | int | 正方形边长（256–2048） |
| `model` | string | `krea` / `anima` / `moss` / `klein` / `klein9` / `zimage` / `sdxl`；不传用 App 当前模型 |
| `loras` | array | 可选。`["名"]`（强度 100）或 `[{"name":"名","pct":80}]`；**不传则继承 App 当前加载的 LoRA** |
| `aspect_ratio` | string | 如 `"9:16"`；App 的七个常用比例用其档位尺寸，其它按长边 1344、16 的倍数换算 |
| `sampler` / `scheduler` | string | **只对本次生效**（不改 App 设置）。sampler：`turbo8`/`turbo4`（仅 MOSS）、`er_sde`、`euler`、`euler_ancestral`、`dpmpp_2m`、`dpmpp_2m_sde`、`res_multistep`、`uni_pc`；scheduler：`simple`、`karras`、`linear`、`exponential`、`normal`、`sgm_uniform`、`beta`。写错忽略 |
| `resolution_sum` | int | 1024–4096、64 的倍数；App 端会再校验。见下面的「提示词比例识别」 |
| `format` | string | `"jpeg"` = complete 的 `image` 是 JPEG base64（并带 `"img":"jpeg"`）；不传 = 裸 RGB base64（旧行为） |

尺寸写法优先级：**提示词里的比例**（需 App 端开关，见下）> `width`+`height` > `aspect_ratio` > `size` > App 当前分辨率。

**极简**：只给 `prompt`，其余全部继承 App 当前设置。

### 提示词比例识别与 `resolution_sum`

App 尺寸卡里有 **「按提示词里的比例出图」开关**（默认关）与 **「分辨率和」滑块**（1024–4096，默认 2048）。

- 开关**关闭**（默认）：提示词里的比例、请求里的 `resolution_sum` 都**不生效**，一切按原有逻辑。
- 开关**打开**：从提示词（原文）里找比例，只认白名单 `1:1、1:2、2:1、2:3、3:2、3:4、4:3、4:5、5:4、9:16、16:9、21:9、9:21`，写法支持 `:` `：` `比`（两侧可空格）；多个取最后一个；`12:30` 这类时间/日期不认。
  - 有比例：本次宽高 = 该比例 + 分辨率和算出（宽高 64 的倍数、比例优先、和允许最多多 128）。2048+9:16 → 768×1344，3072+16:9 → 1984×1152。
  - 分辨率和优先级：请求的 `resolution_sum`（有效时）> App 滑块 > 2048。
  - 比例优先级：**提示词比例 > 请求的 `aspect_ratio` > App 当前比例**。只对这张图生效，不改 App 保存的设置。
  - 宽高仍会过模型上限（单边 ≤2048、面积 cap、SDXL 适配等），以响应里的为准。

示例：

```bash
curl -N -s -X POST http://127.0.0.1:8081/generate \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"1girl, solo, cherry blossoms"}'
```

## 4. 响应（SSE）

`Content-Type: text/event-stream`，每条 `data: <json>`，事件之间空行。

### progress

```json
{"type":"progress","step":4,"total_steps":10,"percent":40}
```

### complete

```json
{"type":"complete","image":"<base64>","width":768,"height":1344,"seed":123456,
 "generation_time_ms":26017,"img":"jpeg","app_seconds":19.3,
 "text_encoder_s":7.4,"refiner_s":0.5,"dit_s":8.5,"vae_s":2.8,"prompt_tokens":24}
```

- **`image` 默认是裸 RGB**：每像素 3 字节，逐行排列，无 alpha、无行填充。1024×1024 对应 base64 长度约 4,194,304 字符。
- 请求带 `"format":"jpeg"` 时 `image` 是 JPEG 的 base64（小约 10 倍），并带 `"img":"jpeg"`。
- `generation_time_ms` 计到**图片写盘完成**；`app_seconds` / `text_encoder_s` / `refiner_s` / `dit_s` / `vae_s` / `prompt_tokens` 是与 App 图片信息面板同口径的阶段耗时（`hex.18+`）。

### error

```json
{"type":"error","message":"..."}
```

## 5. 示例代码

### 5.1 存成 PNG（Python，纯标准库）

```python
import base64, json, struct, zlib, urllib.request

def save_png(path, rgb, w, h):
    raw = b''.join(b'\x00' + rgb[y*w*3:(y+1)*w*3] for y in range(h))
    def chunk(t, d):
        c = t + d
        return struct.pack('>I', len(d)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    png = (b'\x89PNG\r\n\x1a\n'
           + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0))
           + chunk(b'IDAT', zlib.compress(raw))
           + chunk(b'IEND', b''))
    open(path, 'wb').write(png)

req = urllib.request.Request(
    'http://127.0.0.1:8081/generate',
    data=json.dumps({"prompt": "1girl, solo, cherry blossoms"}).encode(),
    headers={'Content-Type': 'application/json'})
with urllib.request.urlopen(req, timeout=1800) as r:
    for line in r:
        line = line.decode('utf-8').strip()
        if not line.startswith('data: '):
            continue
        ev = json.loads(line[6:])
        if ev['type'] == 'progress':
            print(f"\r{ev['percent']:3d}%", end='', flush=True)
        elif ev['type'] == 'complete':
            save_png('out.png', base64.b64decode(ev['image']), ev['width'], ev['height'])
            print(f"\ndone: {ev['width']}x{ev['height']} seed={ev['seed']}")
        elif ev['type'] == 'error':
            print('\nerror:', ev['message'])
```

### 5.2 浏览器（JS，canvas 还原）

```js
const r = await fetch('http://127.0.0.1:8081/generate', {
  method: 'POST',
  headers: {'Content-Type': 'application/json'},
  body: JSON.stringify({prompt: '1girl, solo'})
});
const rd = r.body.getReader(), dec = new TextDecoder();
let buf = '';
for (;;) {
  const {done, value} = await rd.read();
  if (done) break;
  buf += dec.decode(value, {stream: true});
  const lines = buf.split('\n'); buf = lines.pop();
  for (const line of lines) {
    if (!line.startsWith('data: ')) continue;
    const ev = JSON.parse(line.slice(6));
    if (ev.type === 'complete') {
      const bin = atob(ev.image), arr = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
      const cv = document.createElement('canvas');
      cv.width = ev.width; cv.height = ev.height;
      const cx = cv.getContext('2d');
      const img = cx.createImageData(ev.width, ev.height);
      for (let k = 0; k < ev.width * ev.height; k++) {
        img.data[k*4]   = arr[k*3];
        img.data[k*4+1] = arr[k*3+1];
        img.data[k*4+2] = arr[k*3+2];
        img.data[k*4+3] = 255;
      }
      cx.putImageData(img, 0, 0);
      document.body.appendChild(cv);
    }
  }
}
```

## 6. 并发

**同一时间只跑一个任务**：接口与界面生成共用一把锁。忙时 `/generate` 直接返回：

```json
{"type":"error","message":"busy: another generation is running"}
```

调用方应串行，或先用 `/status` 的 `busy` 判断。

## 7. 排错

| 现象 | 原因 / 处理 |
|---|---|
| `connection refused` | App 没运行，或服务没起来（重新打开 App） |
| `Kroma is not running` | 界面被销毁/进程被回收，先打开 App |
| `busy` | 有生成在跑，等结束 |
| 一直无数据 | 模型加载中/排队，客户端超时设长（≥30 分钟） |
| 尺寸不对 | 超出模型限制时按 App 规则修正，以 `complete` 返回的宽高为准 |
| 端口被占用 | 设置 → 接口端口，换一个 |

## 8. 与其它实现的差异

| | LocalDream / HexAnima | 本接口 |
|---|---|---|
| 端口 | 8081 | 8081（可改） |
| `image` | 裸 RGB base64 | 同 |
| 额外 | — | `/props`、`/last.png` |
| 参数继承 | 部分 | 没给就用 App 当前值 |

---

## English summary

A local HTTP API for this fork: `http://127.0.0.1:8081` (configurable in Settings).

- `GET /status`, `GET /props`, `GET /last.png`
- `POST /generate` with JSON `{prompt, steps?, seed?, width?, height?, size?, model?}` → SSE
  (`progress` / `complete` / `error`); only `prompt` is required, everything else falls back to the app's current settings
- `complete.image` is **raw RGB** (3 bytes per pixel, no alpha), like LocalDream; `/last.png` serves the PNG file
- One generation at a time; the app must have been opened once and its process must be alive (enable the 1×1 keep-alive window)
