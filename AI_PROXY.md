# AI 3D 生成后端代理契约

本 App **不内置任何第三方密钥**，也不假定某个具体厂商的 API 形态。所有 AI 能力都通过
一个可替换的适配层访问（`Ai3dGenerationService`），默认实现是「后端代理」。

你需要自己部署一个很薄的后端（任何语言），把第三方 3D 生成服务的密钥留在服务端；
App 只保存「代理地址 + 访问令牌」。

---

## 1. 配置方式

App 内路径：**我的 → AI 3D 生成服务**

| 字段 | 含义 | 示例 |
| --- | --- | --- |
| 后端地址 | 代理服务根地址（https） | `https://api.your-domain.com` |
| 访问令牌 | 你后端签发的令牌，App 会以 `Authorization: Bearer <token>` 发送 | `sk-proxy-xxxx` |
| 模型标识 | 可选，作为 `model` 字段下发给后端，用于选择上游模型 | `tripo-v3` |

配置保存在 SharedPreferences（键：`ai_base_url` / `ai_api_key` / `ai_model_hint`）。

> 生产建议：把这三项换成由登录态派生的短期令牌，并改用 EncryptedSharedPreferences。
> 当前实现保留明文是为了可调试，代码中不含任何默认密钥。

---

## 2. 协议

### 2.1 提交任务

```
POST {baseUrl}/v1/3d/generations
Authorization: Bearer <token>
Content-Type: application/json

{
  "prompt": "一双白色低帮帆布鞋，鞋带细节清晰",
  "format": "glb",
  "model": "tripo-v3"          // 可选
}
```

成功响应（HTTP 200）：

```json
{ "taskId": "abc123" }
```

失败请返回 4xx/5xx，并尽量给出 `error` 或 `message` 字段，App 会原样展示：

```json
{ "error": "quota exceeded" }
```

### 2.2 轮询任务

```
GET {baseUrl}/v1/3d/generations/{taskId}
Authorization: Bearer <token>
```

响应：

```json
{
  "status": "queued" | "running" | "succeeded" | "failed",
  "progress": 0.42,
  "modelUrl": "https://cdn.your-domain.com/out/abc123.glb",
  "name": "白色帆布鞋",
  "error": "上游生成失败"
}
```

字段说明：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `status` | 是 | 别名兼容：`queued/pending`、`running/processing/in_progress`、`succeeded/success/completed/done`、`failed/error/cancelled` |
| `progress` | 否 | 0~1，缺失时 App 显示不确定进度条 |
| `modelUrl` | succeeded 时必填 | 直链，App 用 OkHttp 下载（不经过 WebView，避免 CORS） |
| `name` | 否 | 建议的模型显示名 |
| `error` | failed 时建议 | 失败原因 |

App 轮询间隔 2 秒，最多 300 次（约 10 分钟），可在
`GenerateViewModel` 的 `POLL_INTERVAL_MS` / `MAX_POLLS` 调整。

### 2.3 图片生成 3D

```
POST {baseUrl}/v1/3d/generations/image
Authorization: Bearer <token>
Content-Type: multipart/form-data

file     = jpg / png / webp（必填，≤ 8 MB）
prompt   = 可选，填了会一起送给上游做参考
model    = 可选，同文本路径
```

成功响应与文本路径一致：

```json
{ "taskId": "abc123" }
```

之后用同一个 `GET /v1/3d/generations/{taskId}` 轮询即可，App 无需区分两类任务。

错误码：

| 状态 | 含义 |
| --- | --- |
| 400 | 图片为空 / 格式不支持（只接受 jpg、png、webp 魔数） |
| 401 | 令牌无效 |
| 413 | 超过 8 MB |
| 501 | 当前上游不支持图生 3D |

> 代理层用 multipart 接收，再转成上游要求的形式（base64 或 data URL），
> 因此**不需要任何公网可访问的文件存储**。image 字段名可通过
> `TOKENHUB_IMAGE_FIELD` 配置（默认 `image_base64`）。

---

## 3. 错误映射

| 情况 | App 内表现 |
| --- | --- |
| 未配置地址/令牌 | 「去配置」按钮，不发起任何请求 |
| 连接失败 / 超时 | `网络请求失败：…`，可重试 |
| HTTP 4xx/5xx | 展示服务端 `error`/`message`，可重试 |
| 返回非 JSON / 缺 taskId | `服务端返回的不是合法 JSON` / `服务端未返回 taskId` |
| 任务 failed | 展示上游原因 |
| 轮询超时 | 提示任务可能仍在服务端运行 |

下载完成后仍会经过 `ModelValidator` 校验（GLB 魔数 / 版本 / 长度），
校验不过会删除临时文件并报告原因，不会把坏文件塞进模型库。

---

## 4. 本地联调最小示例（Python 标准库）

> 仓库里已经有一份可直接部署的参考实现：见 [`server/`](server/README.md)。
> 它实现了本文档全部端点，并内置 mock / Tripo / Meshy / 混元 / 自建模型五种上游适配。
> 下面的单文件示例仅用于快速验证，不具备持久化与厂商适配。

```python
from http.server import BaseHTTPRequestHandler, HTTPServer
import json, uuid

TASKS = {}

class H(BaseHTTPRequestHandler):
    def _json(self, code, payload):
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path != "/v1/3d/generations":
            return self._json(404, {"error": "not found"})
        length = int(self.headers.get("Content-Length", 0))
        json.loads(self.rfile.read(length) or b"{}")
        task_id = uuid.uuid4().hex[:8]
        TASKS[task_id] = 0
        self._json(200, {"taskId": task_id})

    def do_GET(self):
        task_id = self.path.rsplit("/", 1)[-1]
        TASKS[task_id] = TASKS.get(task_id, 0) + 1
        if TASKS[task_id] < 3:
            self._json(200, {"status": "running", "progress": TASKS[task_id] / 3})
        else:
            self._json(200, {
                "status": "succeeded",
                "modelUrl": "http://10.0.2.2:8000/demo.glb",   # 换成真实可下载地址
                "name": "联调模型"
            })

HTTPServer(("0.0.0.0", 8000), H).serve_forever()
```

注意：Android 9+ 默认禁止明文 HTTP，本地联调请在 `network_security_config` 中
仅对调试域名放行，或直接使用 https 隧道；不要把明文放行带进正式包。

---

## 5. 换成别的服务商

1. 新建类实现 `Ai3dGenerationService`（3 个方法：`submit` / `poll` / `submitImage`）；
2. 在 `Ai3dServiceFactory.create()` 中按配置返回你的实现；
3. UI、状态机、下载入库逻辑完全复用。

`AiServiceException` 已经区分了 `ConfigurationRequired` / `Network` / `Rejected` /
`Protocol` / `TaskFailed` / `Unsupported`，UI 会据此决定是否展示「重试」或「去配置」。
