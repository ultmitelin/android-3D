# AI 3D 生成代理（薄后端）

App 里的「AI 生成 3D」通过 `Ai3dGenerationService` 访问本代理，**厂商密钥全部留在服务端**，
APK 里只保存「代理地址 + 代理令牌」。协议见仓库根目录 [AI_PROXY.md](../AI_PROXY.md)。

```
App ──Bearer token──► 本代理 ──厂商密钥──► Tripo / Meshy / 混元 / 自建模型
       (只认三个端点)              (状态归一化成 queued|running|succeeded|failed)
```

```
server/
├── app/
│   ├── config.py      环境变量（唯一的配置入口）
│   ├── providers.py   上游适配层：mock / tripo / meshy / hunyuan / custom
│   ├── store.py       SQLite 任务表（重启、多 worker 都不丢轮询）
│   └── main.py        FastAPI：三个端点（文本 / 图片 / 查询）+ 鉴权 + 节流
├── mock_server.py     零依赖版本（只用标准库），用来最快验证链路
├── requirements.txt
├── Dockerfile / docker-compose.yml
└── .env.example
```

---

## 1. 60 秒跑通（mock，不需要任何厂商账号）

```bash
cd server
python -m venv .venv
# Windows: .venv\Scripts\activate     macOS/Linux: source .venv/bin/activate
pip install -r requirements.txt

# 不配 .env 也可以跑，默认就是 mock
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

冒烟测试（另开一个终端）：

```bash
curl -s -X POST http://127.0.0.1:8000/v1/3d/generations \
  -H "Content-Type: application/json" \
  -d '{"prompt":"一只站立的柯基犬"}'
# {"taskId":"..."}

curl -s http://127.0.0.1:8000/v1/3d/generations/<上一步的taskId>
# {"status":"running","progress":0.42}  → 约 8 秒后：
# {"status":"succeeded","progress":1.0,"modelUrl":"http://127.0.0.1:8000/demo.glb","name":"示例模型（mock）"}
```

然后在 App 里（**用 debug 包**，release 包禁明文 HTTP）：

| 字段 | 值 |
| --- | --- |
| 后端地址 | `http://10.0.2.2:8000`（模拟器访问宿主机）<br>真机填 `http://<电脑局域网IP>:8000` |
| 访问令牌 | 随便填（`PROXY_TOKEN` 为空时后端不校验） |
| 模型标识 | 留空 |

`10.0.2.2` 只对 Android 模拟器有效；真机要保证手机和电脑同一网段。

mock 的 `modelUrl` 指向 `GET /demo.glb`，默认直接复用仓库里的内置模型
（`app/src/main/assets/bundled_models/hunyuan3d.glbdat`），所以这次联调一定能下载成功，
能验证到「下载 → GLB 校验 → 入库 → 出现在模型库的 AI 生成分类」整条链路。

想换模型：`MOCK_MODEL_PATH=/path/to/any.glb`。**注意** App 是按内容嗅探格式的，
所以文件叫什么后缀都行，但内容必须是真 GLB。

---

## 2. 接真实厂商

只改 `.env`，App 不用动。

### TokenHub / MaaS 聚合网关（推荐，最省事）

```env
PROVIDER=tokenhub
TOKENHUB_API_KEY=sk-xxxx
# TOKENHUB_MODEL=hy-3d-3.1        # App 里填的「模型标识」会覆盖它
```

这是腾讯云 TokenHub（MaaS）的聚合网关：**只要一个 `sk-` 密钥**，不用 SecretId/SecretKey，
也不用 TC3 签名，两行契约就能跑通。已实测完整链路。

| 调用 | 请求 | 实测响应 |
| --- | --- | --- |
| 提交 | `POST /v1/api/3d/submit` `{model, prompt}` | `{"id":"15170...","object":"3d_job","status":"queued"}` |
| 查询 | `POST /v1/api/3d/query` `{model, id}` | `{"status":"in_progress"}` |
| 完成 | 同上 | `{"status":"completed","data":[{"type":"glb","url":"..."},{"type":"obj",...}]}` |
| 失败 | 同上 | `{"status":"failed","error":{"message":"...","code":"..."}}` |

几个实测要点：

- **查询是 POST，不是 GET**，而且每次都必须带 `model`；
- 状态词表是 `queued` / `in_progress` / `completed` / `failed`，已被别名表覆盖；
- 不返回 progress，App 显示不确定进度条；
- `data[]` 里同时给 `obj`(zip) 和 `glb`，只取 `type==glb`；
- GLB 是 COS 签名直链（实测 33 MB，glTF v2），**签名有效期 24 小时**，App 即时下载没问题；
- 一次生成约 2~4 分钟。App 轮询上限 10 分钟，够用；
- 因为查询要带 model，实现里把本次使用的 model 编进了 `upstream_id`
  （形如 `|hy-3d-3.1|1517...`），所以切模型不会串号。

### Tripo

```env
PROVIDER=tripo
TRIPO_API_KEY=tsk_xxx
# TRIPO_MODEL_VERSION=v2.5-20250123   # 留空用控制台默认模型
```

映射：`POST /v2/openapi/task {type:"text_to_model"}` → 取 `data.task_id`；
轮询 `GET /v2/openapi/task/{id}` → `data.status` / `data.progress`(0~100) /
`data.output.pbr_model|model`。

### Meshy

```env
PROVIDER=meshy
MESHY_API_KEY=msy_xxx
MESHY_MODE=preview        # preview 只出一版网格，快且省额度
```

映射：`POST /openapi/v2/text-to-3d` → 取 `result`；
轮询 `GET /openapi/v2/text-to-3d/{id}` → `status`(PENDING/IN_PROGRESS/SUCCEEDED/FAILED) /
`progress` / `model_urls.glb`。

> Meshy 的 `preview` 只有网格；想要 PBR 贴图需要再调一次 `refine`。当前实现单任务最简路径，
> 需要 refine 时在 `MeshyProvider.submit()` 里把两段串起来即可。

### 腾讯混元 3D

```bash
pip install tencentcloud-sdk-python
```

```env
PROVIDER=hunyuan
HUNYUAN_SECRET_ID=AKIDxxx
HUNYUAN_SECRET_KEY=xxx
HUNYUAN_REGION=ap-guangzhou
HUNYUAN_MODE=rapid          # rapid（快、便宜）| pro（可调面数 / 版本）
```

> [!IMPORTANT]
> 混元生 3D 在 **`ai3d` 产品线**下（`tencentcloud.ai3d.v20250513`），
> 不是 `hunyuan` 对话产品线。接口为 `SubmitHunyuanTo3DRapidJob` / `QueryHunyuanTo3DRapidJob`
> 或对应的 `...ProJob`。走官方 SDK，不再手写 TC3 签名（手写版的服务名与 Action 名会直接
> InvalidAction）。

| 环境变量 | 默认 | 说明 |
| --- | --- | --- |
| `HUNYUAN_MODE` | `rapid` | `rapid` 直接指定 `ResultFormat=GLB`；`pro` 默认返回 obj+glb，因此不传该字段 |
| `HUNYUAN_MODEL` | 空 | 仅 pro：`3.0` / `3.1`（3.1 不支持 LowPoly） |
| `HUNYUAN_ENABLE_PBR` | `true` | 是否生成 PBR 材质 |
| `HUNYUAN_FACE_COUNT` | `0` | 仅 pro：3000~1500000；`0` = 不传（服务端默认 500000） |
| `HUNYUAN_ENDPOINT` | `https://ai3d.tencentcloudapi.com` | 一般不用改 |

几点实现细节：

- 状态词表是 `WAIT` / `RUN` / `FAIL` / `DONE`，已被别名表覆盖；
- 混元**不返回进度**，所以 `progress` 省略，App 显示不确定进度条；
- SDK 是同步的，调用已用 `asyncio.to_thread` 包一层，不会阻塞 FastAPI 事件循环；
- `File3D` 只有 `Type` / `Url` / `PreviewImageUrl`，优先取 `Type=glb`，其次看 URL 后缀；
- 下载链接**有效期 24 小时**，App 是即时下载，正常不会过期。

### 自建模型

把自建服务包成两行契约（字段名很宽松）：

```env
PROVIDER=custom
CUSTOM_BASE_URL=https://my-model.internal
CUSTOM_TOKEN=optional-bearer
```

```
POST {CUSTOM_BASE_URL}/generate   {"prompt":"...","format":"glb","model":"可选"}
  -> {"taskId":"abc"}            （也认 id / task_id）

GET  {CUSTOM_BASE_URL}/tasks/{id}
  -> {"status":"running","progress":0.4}
  （字段兼容：status / progress / modelUrl|url|glb / name / error）
```

好处：你自己的推理服务可以用任何语言，只要吐这两种 JSON，连签名和厂商差异都不用管。

---

## 3. 部署到公网（release 包必须 HTTPS）

App 的 release 版 `network_security_config` **只允许 HTTPS**，所以正式用必须有 TLS。
三种常见做法，按省事程度排序：

### A. 云主机 + Docker（最可控）

```bash
cd server
cp .env.example .env      # 填 PROVIDER / 密钥 / PROXY_TOKEN / PUBLIC_BASE_URL
docker compose up -d --build
docker compose logs -f
```

`docker-compose.yml` 已把 `/srv/data` 挂到 `./data`（SQLite 持久化），
并把内置模型挂进去给 mock 用。

### B. Cloudflare Tunnel（有自己的域名，零证书运维）

```bash
# 容器照上面起在 127.0.0.1:8000，然后在宿主机：
cloudflared tunnel --url http://127.0.0.1:8000
```

拿到 `https://xxx.trycloudflare.com` 填进 App 的「后端地址」即可。
**临时隧道域名每次重启都会变**；长期用请建命名隧道并绑定自有域名。

### C. Nginx / Caddy 反代

Caddy 最省事，一行搞定证书：

```
api.your-domain.com {
    reverse_proxy 127.0.0.1:8000
}
```

Nginx 记得带上 `proxy_set_header Host $host;`，否则 mock 拼出来的
`modelUrl` 会是内网地址（生产用真实厂商时无此问题，因为 URL 由厂商给）。

部署完成后验证：

```bash
curl -s https://api.your-domain.com/healthz
# {"ok":true,"provider":"tripo"}
```

---

## 4. 安全清单

- [ ] `PROXY_TOKEN` 必须设成够长的随机串；为空等于公开接口（启动会打 warning）。
- [ ] 厂商密钥只放在 `.env` / 环境变量，**永远不要**写进 App。
- [ ] `PROXY_TOKEN` 目前是共享静态令牌。上生产建议换成登录态派生的短期令牌
      （在 `require_token` 里改成校验 JWT / session 即可）。
- [ ] 前置一层限流（Nginx `limit_req` / 云厂商 WAF），否则别人可以刷你的生成额度。
- [ ] `PUBLIC_BASE_URL` 填成公网 https 地址，避免 mock 拼出内网链接。
- [ ] 日志里不要打印 prompt 全文与密钥；当前实现只打 taskId / provider / 错误摘要。
- [ ] `GET /demo.glb` 不鉴权（App 下载时不带令牌）。仅 mock 需要，生产可移除该路由。

---

## 5. 排查表

| 现象 | 原因 / 处理 |
| --- | --- |
| App 提示「网络请求失败」 | 地址写错、设备不同网段、release 包用了 `http://` |
| App 提示「访问令牌无效」 | `Authorization` 与 `PROXY_TOKEN` 不一致（注意不要带多余空格） |
| 提交 500 / 启动即崩 | 看日志：多半是 `PROVIDER` 对应环境变量没填，`build()` 会直接报名 |
| 一直 `running` 到 App 超时（10 分钟） | 上游确实慢，或上游接口名/版本不对；看 uvicorn 日志里的 `poll 失败` |
| `modelUrl` 下载 403 / 404 | 厂商直链有时效（几小时）。App 是即时下载，超时才需要续签 |
| 下载成功但入库失败 | 返回的不是真 GLB（比如 200 的 HTML 错误页）。App 会明确报「GLB 魔数不正确」 |
| `progress` 不显示 | 上游没给进度，代理会省略该字段，App 显示不确定进度条，属正常 |

---

## 6. 接下来能做但还没做

- **图片生成 3D**：已接通。代理端点 `POST /v1/3d/generations/image`（multipart），
  App 侧 `ProxyAi3dGenerationService.submitImage()` + 「AI 生成」页的图片选择器。
  TokenHub 的图片字段名未在公开文档里找到，默认发 `image_base64`，
  可用 `TOKENHUB_IMAGE_FIELD` / `TOKENHUB_IMAGE_DATA_URL` 调整。
- **取消任务**：厂商普遍支持 cancel，需要加 `DELETE /v1/3d/generations/{id}`
  以及 App 侧的取消按钮。
- **Webhook 回调**：任务量大时可以把轮询换成厂商回调，减少出站请求。
