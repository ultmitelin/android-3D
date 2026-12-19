"""AI 3D 生成代理 —— 只实现 AI_PROXY.md 约定的两个端点。

    POST /v1/3d/generations          -> { "taskId": "..." }
    GET  /v1/3d/generations/{id}     -> { status, progress?, modelUrl?, name?, error? }

额外提供 `GET /demo.glb`（mock 的产物）与 `GET /healthz`（探活，不需要令牌）。

设计取舍：
  · 鉴权只有一层共享令牌（Authorization: Bearer）。生产环境应换成登录态派生的
    短期令牌，见 README「安全清单」；
  · 轮询带节流（UPSTREAM_MIN_INTERVAL），避免 App 2 秒一次的轮询把上游配额打满；
  · 上游偶发失败不会立刻把任务判死，连续失败 MAX_POLL_FAILURES 次才失败。
"""
from __future__ import annotations

import hmac
import logging
import time
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Optional

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel

from . import providers, store
from .config import Settings

logging.basicConfig(
    level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s"
)
log = logging.getLogger("proxy")

settings = Settings()


@asynccontextmanager
async def lifespan(app: FastAPI):
    store.init_db(settings)
    app.state.provider = providers.build(settings)
    if not settings.proxy_token:
        log.warning(
            "PROXY_TOKEN 为空：接口当前允许匿名访问，仅可用于本地联调，切勿直接对公网开放"
        )
    log.info("db=%s provider=%s", settings.db_path, app.state.provider.name)
    yield
    await providers.aclose()


app = FastAPI(title="3DCompare AI 3D Proxy", version="1.0.0", lifespan=lifespan)


@app.exception_handler(HTTPException)
async def _http_error(request: Request, exc: HTTPException) -> JSONResponse:
    """App 侧只解析 error / message 字段，这里统一成 {"error": ...}。"""
    return JSONResponse({"error": exc.detail}, status_code=exc.status_code)


# --------------------------------------------------------------------------- #
# 鉴权
# --------------------------------------------------------------------------- #

def require_token(authorization: Optional[str] = Header(default=None)) -> None:
    expected_token = settings.proxy_token
    if not expected_token:
        return  # 未设置令牌 = 显式放开（启动时已打警告）
    expected = f"Bearer {expected_token}"
    provided = (authorization or "").strip()
    if not provided or not hmac.compare_digest(provided, expected):
        raise HTTPException(status_code=401, detail="访问令牌无效")


# --------------------------------------------------------------------------- #
# 请求模型
# --------------------------------------------------------------------------- #

class GenerateRequest(BaseModel):
    prompt: str = ""
    format: str = "glb"
    model: Optional[str] = None
    #: 图片生成 3D 预留字段；当前只透传给支持它的上游
    imageUrl: Optional[str] = None


# --------------------------------------------------------------------------- #
# 端点
# --------------------------------------------------------------------------- #

@app.get("/healthz")
async def healthz() -> dict:
    return {"ok": True, "provider": settings.provider}


@app.post("/v1/3d/generations")
async def create_generation(
    request: Request,
    body: GenerateRequest,
    _: None = Depends(require_token),
) -> dict:
    prompt = (body.prompt or "").strip()
    if not prompt:
        raise HTTPException(status_code=400, detail="prompt 不能为空")

    provider = request.app.state.provider
    model_hint = (body.model or "").strip()
    try:
        upstream_id = await provider.submit(prompt, body.format or "glb", model_hint)
    except providers.ProviderError as exc:
        log.warning("submit 失败 provider=%s: %s", provider.name, exc.message)
        raise HTTPException(status_code=exc.status_code, detail=exc.message) from exc

    task = store.create_task(
        settings, provider.name, upstream_id, prompt, body.format or "glb", model_hint or None
    )
    log.info("已提交 task=%s provider=%s upstream=%s", task["task_id"], provider.name, upstream_id)
    return {"taskId": task["task_id"]}


@app.get("/v1/3d/generations/{task_id}")
async def get_generation(
    task_id: str,
    request: Request,
    _: None = Depends(require_token),
) -> dict:
    task = store.get_task(settings, task_id)
    if task is None:
        raise HTTPException(status_code=404, detail="任务不存在或已过期")

    if task["status"] in (providers.SUCCEEDED, providers.FAILED):
        return store.to_payload(task)

    # 节流：距上次真正访问上游不足阈值时，直接回放上一次的状态
    if time.time() - (task["polled_at"] or 0) < settings.upstream_min_interval:
        return store.to_payload(task)

    provider = request.app.state.provider
    try:
        snapshot = await provider.poll(task["upstream_id"])
    except providers.ProviderError as exc:
        failures = int(task["failures"] or 0) + 1
        if failures >= settings.max_poll_failures:
            log.warning("任务 %s 连续 %s 次轮询失败，判定失败：%s", task_id, failures, exc.message)
            return store.to_payload(store.fail_task(settings, task_id, exc.message))
        log.warning("任务 %s 第 %s 次轮询失败（稍后重试）：%s", task_id, failures, exc.message)
        store.touch(settings, task_id, failures=failures)
        return store.to_payload(store.get_task(settings, task_id) or task)

    # mock 返回的是相对地址（/demo.glb），这里补成 App 可直连的绝对地址
    if snapshot.model_url and snapshot.model_url.startswith("/"):
        snapshot.model_url = providers.download_base(
            settings, str(request.base_url)
        ) + snapshot.model_url

    # 上游没有给名字时，用提示词前 16 个字符兜底，模型库里更好认
    default_name = (task["prompt"] or "")[:16]
    updated = store.apply_snapshot(settings, task_id, snapshot, default_name=default_name)
    if snapshot.status == providers.SUCCEEDED:
        log.info("任务 %s 完成：%s", task_id, snapshot.model_url)
    return store.to_payload(updated)


def _sniff_image(blob: bytes) -> Optional[str]:
    """按魔数识别图片类型；识别不了就返回 None。

    为什么必须嗅探而不是信 Content-Type：App 可能传 application/octet-stream，
    而混元只接受 jpg/png/webp，提前在代理层拦住能给出可读的错误。
    """
    if blob.startswith(b"\xff\xd8\xff"):
        return "image/jpeg"
    if blob.startswith(b"\x89PNG\r\n\x1a\n"):
        return "image/png"
    if blob[:4] == b"RIFF" and blob[8:12] == b"WEBP":
        return "image/webp"
    return None


@app.post("/v1/3d/generations/image")
async def create_image_generation(
    request: Request,
    file: UploadFile = File(..., description="jpg/png/webp 图片"),
    prompt: str = Form(default=""),
    model: str = Form(default=""),
    _: None = Depends(require_token),
) -> dict:
    """图片生成 3D。

    App 用 multipart/form-data 上传，代理转成上游要求的形式（base64 或 data URL），
    因此不需要任何公网可访问的文件存储。
    """
    blob = await file.read()
    if not blob:
        raise HTTPException(status_code=400, detail="图片为空")
    if len(blob) > settings.image_max_bytes:
        limit_mb = settings.image_max_bytes / 1024 / 1024
        raise HTTPException(
            status_code=413,
            detail=f"图片过大（{len(blob) / 1024 / 1024:.1f} MB），上限 {limit_mb:.0f} MB",
        )

    mime = _sniff_image(blob)
    if mime is None:
        raise HTTPException(
            status_code=400, detail="图片格式不支持，仅接受 jpg / png / webp"
        )

    provider = request.app.state.provider
    prompt = (prompt or "").strip()
    model_hint = (model or "").strip()
    try:
        upstream_id = await provider.submit_image(blob, mime, prompt, "glb", model_hint)
    except providers.ProviderError as exc:
        log.warning("submit_image 失败 provider=%s: %s", provider.name, exc.message)
        raise HTTPException(status_code=exc.status_code, detail=exc.message) from exc

    # prompt 列同时当「模型显示名」用；图生 3D 也要有个可读名字
    label = f"图片生成：{prompt}" if prompt else "图片生成 3D"
    task = store.create_task(
        settings, provider.name, upstream_id, label, "glb", model_hint or None
    )
    log.info(
        "已提交图生 3D task=%s provider=%s mime=%s bytes=%d",
        task["task_id"], provider.name, mime, len(blob),
    )
    return {"taskId": task["task_id"]}


@app.get("/demo.glb")
async def demo_model() -> FileResponse:
    """mock 模式下的示例模型（App 用 OkHttp 直接下载，不带令牌，因此这里不鉴权）。"""
    path = Path(settings.mock_model_path)
    if not path.is_file():
        raise HTTPException(
            status_code=404,
            detail=f"示例模型不存在：{path}；请设置 MOCK_MODEL_PATH 指向一个 .glb 文件",
        )
    return FileResponse(path, media_type="model/gltf-binary", filename="demo.glb")
