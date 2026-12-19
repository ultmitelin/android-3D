"""上游 3D 生成服务适配层。

对外只有两个动作：
  · submit(prompt, fmt, model_hint) -> upstream_id
  · poll(upstream_id) -> Snapshot（已归一化成 queued/running/succeeded/failed）

新增厂商 = 加一个 Provider 子类 + 在 build() 里注册一行，主流程不用改。
各家的字段名随版本可能调整，因此这里的解析全部是「多重兜底」写法，
不会因为某个可选字段改名就直接崩掉。
"""
from __future__ import annotations

import asyncio
import base64
import logging
import time
from dataclasses import dataclass
from typing import Any, Optional

import httpx

from .config import Settings

log = logging.getLogger("proxy.providers")

QUEUED = "queued"
RUNNING = "running"
SUCCEEDED = "succeeded"
FAILED = "failed"

_ALIASES = {
    # queued
    "queued": QUEUED, "queue": QUEUED, "pending": QUEUED, "wait": QUEUED,
    "waiting": QUEUED, "submitted": QUEUED, "created": QUEUED,
    # running
    "running": RUNNING, "run": RUNNING, "processing": RUNNING,
    "in_progress": RUNNING, "inprogress": RUNNING, "working": RUNNING,
    # succeeded
    "succeeded": SUCCEEDED, "success": SUCCEEDED, "completed": SUCCEEDED,
    "complete": SUCCEEDED, "done": SUCCEEDED, "finished": SUCCEEDED,
    # failed
    "failed": FAILED, "fail": FAILED, "error": FAILED,
    "cancelled": FAILED, "canceled": FAILED, "expired": FAILED,
}


def normalize_status(raw: Any, default: str = FAILED) -> str:
    if not isinstance(raw, str):
        return default
    return _ALIASES.get(raw.strip().lower(), default)


def normalize_progress(value: Any) -> Optional[float]:
    """上游可能给 0~100 也可能给 0~1，统一成 0~1；无法解析则返回 None。"""
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    if number != number:  # NaN
        return None
    if number > 1.0:
        number /= 100.0
    return max(0.0, min(1.0, number))


@dataclass
class Snapshot:
    """一次上游查询的归一化结果。"""

    status: str
    progress: Optional[float] = None
    model_url: Optional[str] = None
    name: Optional[str] = None
    error: Optional[str] = None


class ProviderError(Exception):
    """统一的上游错误。status_code 会透传给客户端，便于区分 4xx/5xx。"""

    def __init__(self, message: str, status_code: int = 502, code: str = "UPSTREAM_ERROR"):
        super().__init__(message)
        self.message = message
        self.status_code = status_code
        self.code = code


# --------------------------------------------------------------------------- #
# 共享 HTTP 客户端
# --------------------------------------------------------------------------- #

_client: Optional[httpx.AsyncClient] = None


def _http() -> httpx.AsyncClient:
    global _client
    if _client is None:
        _client = httpx.AsyncClient(
            timeout=httpx.Timeout(30.0, connect=10.0),
            headers={"Accept": "application/json"},
        )
    return _client


async def aclose() -> None:
    global _client
    if _client is not None:
        await _client.aclose()
        _client = None


def _message_of(payload: Any, fallback: str = "") -> str:
    """从各种错误结构里挖出人可读的说明。

    已知的几种形态：
      {"error": "quota exceeded"}                         OpenAI 风格平钺
      {"error": {"message": "...", "message_zh": "..."}}  TokenHub 风格（嵌套，双语言）
      {"Response": {"Error": {"Code": "...", "Message": "..."}}}   腾讯云 v3
      {"message": ...} / {"msg": ...} / {"detail": ...}
    因此 error / Error 字段既可能是字符串也可能是对象，必须递归。
    """
    if isinstance(payload, str):
        return payload.strip()[:300] or fallback
    if isinstance(payload, dict):
        # 优先中文提示：这个代理是给中文 App 用的，message_zh 比 message 好读。
        # （TokenHub 的 400 会把 message 写成英文、message_zh 写成中文）
        for key in ("message_zh", "MessageZh", "zh_message"):
            zh = payload.get(key)
            if isinstance(zh, str) and zh.strip():
                return zh.strip()[:300]

        for key in ("error", "Error", "Response", "message", "Message", "msg",
                    "detail", "error_msg"):
            value = payload.get(key)
            if isinstance(value, str) and value.strip():
                return value.strip()[:300]
            if isinstance(value, (dict, list)):
                nested = _message_of(value, "")
                if nested:
                    return nested

        # 只剩错误码时也别丢：401006 这类代码是查文档的唯一下手点
        code = payload.get("code") or payload.get("Code")
        if isinstance(code, (str, int)) and str(code).strip():
            return f"错误码 {code}"
    elif isinstance(payload, list):
        for item in payload:
            nested = _message_of(item, "")
            if nested:
                return nested
    return fallback


# --------------------------------------------------------------------------- #
# 基类
# --------------------------------------------------------------------------- #

class Provider:
    name = "base"

    def __init__(self, settings: Settings):
        self.settings = settings

    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        raise NotImplementedError

    async def poll(self, upstream_id: str) -> Snapshot:
        raise NotImplementedError

    async def submit_image(
        self, image: bytes, mime: str, prompt: str, fmt: str, model_hint: str
    ) -> str:
        """图片生成 3D。默认不支持，由具体上游覆盖。"""
        raise ProviderError(
            f"当前上游（{self.name}）不支持图片生成 3D，请改用文本生成",
            status_code=501,
            code="UNSUPPORTED",
        )

    async def _json(self, method: str, url: str, **kwargs: Any) -> dict:
        """发请求并把非 2xx / 非 JSON 统一转成 ProviderError。"""
        try:
            response = await _http().request(method, url, **kwargs)
        except httpx.HTTPError as exc:
            raise ProviderError(f"请求上游失败：{exc}") from exc

        raw = response.text or ""
        if response.status_code >= 400:
            parsed: Any = None
            try:
                parsed = response.json()
            except ValueError:
                parsed = raw
            detail = _message_of(parsed, "")
            # 上游的错误结构不固定（已知就有 error/message/Response.Error 三种），
            # 拿不到可读信息时把原始响应前 400 字符打出来，否则只看到一个
            # 光秃的 "HTTP 400"，完全无从下手。
            if not detail:
                snippet = raw.strip()[:400] or "(空响应)"
                detail = f"HTTP {response.status_code}，上游未给出原因。原始响应：{snippet}"
            log.warning(
                "上游 %s %s 返回 %d：%s", method, url, response.status_code, detail
            )
            raise ProviderError(f"上游拒绝：{detail}")

        try:
            data = response.json()
        except ValueError as exc:
            raise ProviderError("上游返回的不是合法 JSON") from exc
        if not isinstance(data, dict):
            raise ProviderError("上游返回结构异常（预期 JSON 对象）")
        return data


# --------------------------------------------------------------------------- #
# mock：不依赖任何厂商，用来打通 App 全链路
# --------------------------------------------------------------------------- #

class MockProvider(Provider):
    """按时间线性推进的假任务，成功后返回代理自己提供的 /demo.glb。

    进度由 upstream_id 里携带的起始时间戳推导，因此无状态、重启也不乱。
    """

    name = "mock"

    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        return f"mock-{int(time.time() * 1000)}"

    async def submit_image(
        self, image: bytes, mime: str, prompt: str, fmt: str, model_hint: str
    ) -> str:
        # mock 不关心图片内容，照样走时间推进，方便 App 端联调
        log.info("mock 收到图片 %s，%d 字节", mime, len(image))
        return await self.submit(prompt, fmt, model_hint)

    async def poll(self, upstream_id: str) -> Snapshot:
        delay = max(1.0, self.settings.mock_delay_seconds)
        started_ms = 0
        if upstream_id.startswith("mock-"):
            try:
                started_ms = int(upstream_id.split("-", 1)[1])
            except (IndexError, ValueError):
                started_ms = 0
        if started_ms <= 0:
            started_ms = int(time.time() * 1000)

        elapsed = max(0.0, time.time() - started_ms / 1000.0)
        progress = min(1.0, elapsed / delay)
        if progress < 0.15:
            return Snapshot(status=QUEUED, progress=None)
        if progress < 1.0:
            return Snapshot(status=RUNNING, progress=round(progress, 3))
        return Snapshot(
            status=SUCCEEDED,
            progress=1.0,
            model_url=self.settings.public_base_url + "/demo.glb",
            name="示例模型（mock）",
        )


# --------------------------------------------------------------------------- #
# Tripo（v2 OpenAPI，Bearer 鉴权）
# --------------------------------------------------------------------------- #

class TripoProvider(Provider):
    name = "tripo"

    def _headers(self) -> dict:
        return {"Authorization": f"Bearer {self.settings.tripo_api_key}"}

    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        payload: dict[str, Any] = {"type": "text_to_model", "prompt": prompt}
        version = (model_hint or self.settings.tripo_model_version).strip()
        if version:
            payload["model_version"] = version
        data = await self._json(
            "POST", f"{self.settings.tripo_base_url}/v2/openapi/task",
            headers=self._headers(), json=payload,
        )
        body = data.get("data") if isinstance(data.get("data"), dict) else {}
        task_id = body.get("task_id") or body.get("id") or data.get("task_id")
        if not task_id:
            raise ProviderError(_message_of(data, "Tripo 未返回 task_id"))
        return str(task_id)

    async def poll(self, upstream_id: str) -> Snapshot:
        data = await self._json(
            "GET", f"{self.settings.tripo_base_url}/v2/openapi/task/{upstream_id}",
            headers=self._headers(),
        )
        body = data.get("data") if isinstance(data.get("data"), dict) else {}
        raw_status = body.get("status") or data.get("status")
        status = normalize_status(raw_status)
        output = body.get("output") if isinstance(body.get("output"), dict) else {}
        url = output.get("pbr_model") or output.get("model") or output.get("base_model")
        error = None
        if status == FAILED:
            error = _message_of(body, f"Tripo 任务失败（status={raw_status}）")
        if status == SUCCEEDED and not url:
            status = FAILED
            error = "Tripo 报告成功但没有返回模型地址"
        return Snapshot(
            status=status,
            progress=normalize_progress(body.get("progress")),
            model_url=url,
            error=error,
        )


# --------------------------------------------------------------------------- #
# Meshy（OpenAPI v2，Bearer 鉴权）
# --------------------------------------------------------------------------- #

class MeshyProvider(Provider):
    name = "meshy"

    def _headers(self) -> dict:
        return {"Authorization": f"Bearer {self.settings.meshy_api_key}"}

    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        payload: dict[str, Any] = {
            "mode": self.settings.meshy_mode or "preview",
            "prompt": prompt,
            "art_style": "realistic",
            "should_remesh": True,
        }
        if model_hint:
            # Meshy 用 ai_model 选择上游版本；多余字段会被忽略，不会导致 4xx
            payload["ai_model"] = model_hint
        data = await self._json(
            "POST", f"{self.settings.meshy_base_url}/openapi/v2/text-to-3d",
            headers=self._headers(), json=payload,
        )
        task_id = data.get("result") or data.get("id") or data.get("taskId")
        if not task_id:
            raise ProviderError(_message_of(data, "Meshy 未返回 task id"))
        return str(task_id)

    async def poll(self, upstream_id: str) -> Snapshot:
        data = await self._json(
            "GET", f"{self.settings.meshy_base_url}/openapi/v2/text-to-3d/{upstream_id}",
            headers=self._headers(),
        )
        raw_status = data.get("status")
        status = normalize_status(raw_status)
        urls = data.get("model_urls") if isinstance(data.get("model_urls"), dict) else {}
        url = urls.get("glb") or urls.get("gltf") or data.get("model_url")
        error = None
        if status == FAILED:
            task_error = data.get("task_error")
            if isinstance(task_error, dict):
                error = _message_of(task_error, "Meshy 生成失败")
            else:
                error = _message_of(data, f"Meshy 任务失败（status={raw_status}）")
        if status == SUCCEEDED and not url:
            status = FAILED
            error = "Meshy 报告成功但没有返回 GLB 地址"
        return Snapshot(
            status=status,
            progress=normalize_progress(data.get("progress")),
            model_url=url,
            error=error,
        )


# --------------------------------------------------------------------------- #
# 腾讯混元 3D（官方 SDK：tencentcloud.ai3d.v20250513）
# --------------------------------------------------------------------------- #
#
# 为什么改用官方 SDK 而不是手写 TC3 签名：
#   · 混元生 3D 落在 **ai3d** 产品线下（不是 hunyuan 对话产品线）。
#     手写版把服务名当成 hunyuan、Action 写成 SubmitHunyuanTo3DJob，
#     实际并不存在，会直接 InvalidAction；SDK 与文档保持一致，不会过期。
#   · 两档能力：Rapid（快、便宜）与 Pro（可指定面数 / 生成类型 / 模型版本）。
#   · 状态词表是 WAIT / RUN / FAIL / DONE，已被 normalize_status 的别名表覆盖。
#
# SDK 是同步（requests）的，这里用 asyncio.to_thread 包一层，
# 否则会阻塞 FastAPI 的事件循环，多个用户同时生成时会互相卡住。

def _hunyuan_sdk():
    """延迟导入 SDK：只有真正用 PROVIDER=hunyuan 时才需要安装它。"""
    try:
        from tencentcloud.ai3d.v20250513 import ai3d_client, models
        from tencentcloud.common import credential
        from tencentcloud.common.profile.client_profile import ClientProfile
        from tencentcloud.common.profile.http_profile import HttpProfile
    except ImportError as exc:  # pragma: no cover - 取决于部署环境
        raise ProviderError(
            "缺少腾讯云 SDK，请执行：pip install tencentcloud-sdk-python",
            status_code=503,
            code="CONFIG",
        ) from exc
    return ai3d_client, models, credential, ClientProfile, HttpProfile


def ensure_hunyuan_sdk() -> None:
    """启动期调用，让缺失依赖在启动时就报错，而不是等用户点提交。"""
    _hunyuan_sdk()


class HunyuanProvider(Provider):
    name = "hunyuan"

    def __init__(self, settings: Settings):
        super().__init__(settings)
        ai3d_client, self._models, credential, ClientProfile, HttpProfile = _hunyuan_sdk()
        http_profile = HttpProfile()
        http_profile.endpoint = settings.hunyuan_endpoint.split("://", 1)[-1].rstrip("/")
        http_profile.reqTimeout = 30
        client_profile = ClientProfile()
        client_profile.httpProfile = http_profile
        self._client = ai3d_client.Ai3dClient(
            credential.Credential(
                settings.hunyuan_secret_id, settings.hunyuan_secret_key
            ),
            settings.hunyuan_region,
            client_profile,
        )
        self._mode = (settings.hunyuan_mode or "rapid").lower()

    # ---------------------------------------------------------------- 内部
    def _call_sync(self, method: str, request) -> Any:
        """调用 SDK 并把 TencentCloudSDKException 统一成 ProviderError。"""
        try:
            return getattr(self._client, method)(request)
        except Exception as exc:  # SDK 异常类型在 common 里，避免额外 import
            code = getattr(exc, "code", "") or exc.__class__.__name__
            message = getattr(exc, "message", "") or str(exc)
            log.warning("混元 %s 失败 [%s] %s", method, code, message)
            raise ProviderError(f"混元接口报错（{code}）：{message}") from exc

    def _submit_sync(
        self, prompt: str, fmt: str, image: Optional[bytes] = None
    ) -> str:
        models = self._models
        # 混元要求 Prompt 与 ImageBase64/ImageUrl 二选一，不能同时给。
        # 因此图生 3D 时只传图片，prompt 仅用作模型命名参考。
        image_b64 = (
            base64.b64encode(image).decode("ascii") if image else None
        )
        if self._mode == "pro":
            request = models.SubmitHunyuanTo3DProJobRequest()
            if image_b64:
                request.ImageBase64 = image_b64
            else:
                request.Prompt = prompt
            if self.settings.hunyuan_model:
                request.Model = self.settings.hunyuan_model
            if not self.settings.hunyuan_enable_pbr:
                request.EnablePBR = False
            elif self.settings.hunyuan_enable_pbr:
                request.EnablePBR = True
            if self.settings.hunyuan_face_count > 0:
                request.FaceCount = self.settings.hunyuan_face_count
            # Pro 的 ResultFormat 只接受 STL/USDZ/FBX；不传则默认返回 obj + glb，
            # 因此这里刻意不设置，让 GLB 白送。
            response = self._call_sync("SubmitHunyuanTo3DProJob", request)
        else:
            request = models.SubmitHunyuanTo3DRapidJobRequest()
            if image_b64:
                request.ImageBase64 = image_b64
            else:
                request.Prompt = prompt
            # Rapid 支持直接指定 GLB（App 只认 GLB）
            request.ResultFormat = "GLB"
            request.EnablePBR = bool(self.settings.hunyuan_enable_pbr)
            response = self._call_sync("SubmitHunyuanTo3DRapidJob", request)

        job_id = getattr(response, "JobId", None)
        if not job_id:
            raise ProviderError("混元未返回 JobId")
        return str(job_id)

    def _poll_sync(self, upstream_id: str) -> Snapshot:
        models = self._models
        method = "QueryHunyuanTo3DProJob" if self._mode == "pro" else "QueryHunyuanTo3DRapidJob"
        request = (
            models.QueryHunyuanTo3DProJobRequest()
            if self._mode == "pro"
            else models.QueryHunyuanTo3DRapidJobRequest()
        )
        request.JobId = upstream_id
        response = self._call_sync(method, request)

        raw_status = getattr(response, "Status", None)
        status = normalize_status(raw_status)
        error = None
        if status == FAILED:
            code = getattr(response, "ErrorCode", "") or ""
            message = getattr(response, "ErrorMessage", "") or ""
            error = (f"{code}：{message}".strip("：") if (code or message)
                     else f"混元任务失败（Status={raw_status}）")

        url = _pick_glb(getattr(response, "ResultFile3Ds", None))
        if status == SUCCEEDED and not url:
            status = FAILED
            error = "混元报告成功但没有返回 GLB 文件"

        return Snapshot(
            status=status,
            progress=None,  # 混元不返回进度，App 会显示不确定进度条
            model_url=url,
            error=error,
        )

    # ---------------------------------------------------------------- 接口
    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        return await asyncio.to_thread(self._submit_sync, prompt, fmt)

    async def submit_image(
        self, image: bytes, mime: str, prompt: str, fmt: str, model_hint: str
    ) -> str:
        return await asyncio.to_thread(self._submit_sync, prompt, fmt, image)

    async def poll(self, upstream_id: str) -> Snapshot:
        return await asyncio.to_thread(self._poll_sync, upstream_id)


def _pick_glb(files: Any) -> Optional[str]:
    """从 ResultFile3Ds 里挑 GLB；优先按 Type 匹配，其次看 URL 后缀。"""
    if not isinstance(files, list):
        return None
    fallback: Optional[str] = None
    for item in files:
        url = getattr(item, "Url", None) or (
            item.get("Url") if isinstance(item, dict) else None
        )
        if not url:
            continue
        kind = str(
            getattr(item, "Type", None)
            or (item.get("Type", "") if isinstance(item, dict) else "")
        ).lower()
        if kind == "glb" or str(url).lower().split("?")[0].endswith(".glb"):
            return str(url)
        if fallback is None:
            fallback = str(url)
    return fallback


# --------------------------------------------------------------------------- #
# 腾讯 TokenHub / MaaS 聚合网关（推荐）
# --------------------------------------------------------------------------- #
#
# 为什么加了它：官方 ai3d 需要 SecretId/SecretKey + TC3 签名；TokenHub 只要一个
# `sk-...` 网关密钥，两行契约就能跑通，而且直接返回 GLB。
# 实测（hy-3d-3.1）：
#   POST /v1/api/3d/submit  {model, prompt} -> {id, status:"queued", ...}
#   POST /v1/api/3d/query   {model, id}     -> {status:"in_progress"}
#                                            -> {status:"completed", data:[{type,url},...]}
#                                            -> {status:"failed", error:{message,code}}
# 注意：查询是 POST（不是 GET），且每次都要带 model。
#
# 实测的完整状态机与字段（hy-3d-3.1）：
#   submit -> {"id":"1517061920133234688","object":"3d_job","status":"queued"}
#   query  -> {"status":"in_progress"}
#   query  -> {"status":"completed","data":[{"type":"obj","url":"...zip"},
#                                              {"type":"glb","url":"...glb",
#                                               "preview_image_url":"...png"}]}
#   query  -> {"status":"failed","error":{"message":"任务不存在。","code":"FailedOperation.JobNotFound"}}
# 三十分钟内能跑完；不返回 progress；GLB 是签名直链（实测 33MB，glTF v2）。

_MODEL_SEP = "|"

class TokenHubProvider(Provider):
    name = "tokenhub"

    def _headers(self) -> dict:
        return {"Authorization": f"Bearer {self.settings.tokenhub_api_key}"}

    def _model(self, model_hint: str) -> str:
        return (model_hint or self.settings.tokenhub_model or "hy-3d-3.1").strip()

    def _url(self, path: str) -> str:
        return self.settings.tokenhub_base_url + path

    @staticmethod
    def _split(upstream_id: str) -> tuple[str, str]:
        """兼容两种 upstream_id：带 model 前缀的，以及早期只有 job id 的。"""
        parts = str(upstream_id).split(_MODEL_SEP)
        if len(parts) == 3 and not parts[0] and parts[1]:
            return parts[1], parts[2]
        return "", str(upstream_id)

    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        model = self._model(model_hint)
        data = await self._json(
            "POST", self._url("/v1/api/3d/submit"),
            headers=self._headers(),
            json={"model": model, "prompt": prompt},
        )
        job_id = data.get("id") or data.get("task_id") or data.get("taskId")
        if not job_id:
            raise ProviderError(_message_of(data, "TokenHub 未返回任务 id"))
        # 查询必须带相同的 model，而库表里只有 upstream_id，
        # 所以把本次使用的 model 编进 upstream_id，轮询时再拆开。
        return f"{_MODEL_SEP}{model}{_MODEL_SEP}{job_id}"

    async def submit_image(
        self, image: bytes, mime: str, prompt: str, fmt: str, model_hint: str
    ) -> str:
        """图生 3D。

        TokenHub 对同一任务的 query 必须带 model，所以和文本路径共用
        upstream_id 编码（|model|jobId）。

        图片字段名未在公开文档里找到，因此做成可配置：
          TOKENHUB_IMAGE_FIELD 默认 image_base64
          TOKENHUB_IMAGE_DATA_URL=true 时发送 data:image/...;base64,... 前缀
        上游若报「未知字段」只需改环境变量，不用改代码。
        """
        import base64

        model = self._model(model_hint)
        encoded = base64.b64encode(image).decode("ascii")
        if self.settings.tokenhub_image_data_url:
            encoded = f"data:{mime};base64,{encoded}"

        payload: dict[str, Any] = {
            "model": model,
            self.settings.tokenhub_image_field: encoded,
        }
        # 混元要求 prompt 与 image 二选一，但多数字段能共存；有就带上
        if prompt.strip():
            payload["prompt"] = prompt.strip()

        data = await self._json(
            "POST", self._url("/v1/api/3d/submit"),
            headers=self._headers(),
            json=payload,
        )
        job_id = data.get("id") or data.get("task_id") or data.get("taskId")
        if not job_id:
            raise ProviderError(_message_of(data, "TokenHub 未返回任务 id"))
        return f"{_MODEL_SEP}{model}{_MODEL_SEP}{job_id}"

    async def poll(self, upstream_id: str) -> Snapshot:
        model, job_id = self._split(upstream_id)
        data = await self._json(
            "POST", self._url("/v1/api/3d/query"),
            headers=self._headers(),
            json={"model": model, "id": job_id},
        )
        raw_status = data.get("status")
        status = normalize_status(raw_status)

        error = None
        if status == FAILED:
            err = data.get("error")
            error = _message_of(err, f"TokenHub 任务失败（status={raw_status}）")

        url = _pick_typed_url(data.get("data"))
        if status == SUCCEEDED and not url:
            status = FAILED
            error = "TokenHub 报告完成但没有返回 GLB 地址"

        return Snapshot(
            status=status,
            progress=None,  # 网关不返回进度，App 显示不确定进度条
            model_url=url,
            error=error,
        )


def _pick_typed_url(items: Any) -> Optional[str]:
    """从 [{type,url}] 里挑 GLB。字段是小写 type / url（实测）。"""
    if not isinstance(items, list):
        return None
    fallback: Optional[str] = None
    for item in items:
        if not isinstance(item, dict):
            continue
        url = item.get("url") or item.get("Url") or item.get("file_url")
        if not url:
            continue
        kind = str(item.get("type") or item.get("Type") or "").lower()
        if kind == "glb" or str(url).lower().split("?")[0].endswith(".glb"):
            return str(url)
        if fallback is None:
            fallback = str(url)
    return fallback


# --------------------------------------------------------------------------- #
# 自建模型服务（字段名更宽松，方便用任何语言实现）
# --------------------------------------------------------------------------- #

class CustomProvider(Provider):
    name = "custom"

    def _headers(self) -> dict:
        if not self.settings.custom_token:
            return {}
        return {"Authorization": f"Bearer {self.settings.custom_token}"}

    async def submit(self, prompt: str, fmt: str, model_hint: str) -> str:
        payload: dict[str, Any] = {"prompt": prompt, "format": fmt}
        if model_hint:
            payload["model"] = model_hint
        data = await self._json(
            "POST", f"{self.settings.custom_base_url}/generate",
            headers=self._headers(), json=payload,
        )
        task_id = data.get("taskId") or data.get("task_id") or data.get("id")
        if not task_id:
            raise ProviderError(_message_of(data, "自建服务未返回 taskId"))
        return str(task_id)

    async def poll(self, upstream_id: str) -> Snapshot:
        data = await self._json(
            "GET", f"{self.settings.custom_base_url}/tasks/{upstream_id}",
            headers=self._headers(),
        )
        status = normalize_status(data.get("status"))
        url = (
            data.get("modelUrl")
            or data.get("model_url")
            or data.get("url")
            or data.get("glb")
        )
        return Snapshot(
            status=status,
            progress=normalize_progress(data.get("progress")),
            model_url=url,
            name=data.get("name"),
            error=_message_of(data, "自建服务报告失败") if status == FAILED else None,
        )


# --------------------------------------------------------------------------- #
# 工厂
# --------------------------------------------------------------------------- #

_REQUIRED = {
    "mock": (),
    "tripo": (("tripo_api_key", "TRIPO_API_KEY"),),
    "meshy": (("meshy_api_key", "MESHY_API_KEY"),),
    "hunyuan": (
        ("hunyuan_secret_id", "HUNYUAN_SECRET_ID"),
        ("hunyuan_secret_key", "HUNYUAN_SECRET_KEY"),
    ),
    "tokenhub": (("tokenhub_api_key", "TOKENHUB_API_KEY"),),
    "custom": (("custom_base_url", "CUSTOM_BASE_URL"),),
}


def build(settings: Settings) -> Provider:
    """启动时构造一次；配置缺失直接在启动期报错，而不是等到用户点提交。"""
    name = settings.provider or "mock"
    if name not in _REQUIRED:
        raise ProviderError(
            f"未知的 PROVIDER={name}，可选：{', '.join(sorted(_REQUIRED))}",
            status_code=500,
            code="CONFIG",
        )
    for attr, env_name in _REQUIRED[name]:
        settings.require(getattr(settings, attr), env_name)

    # 混元额外要求官方 SDK 已安装（缺失时启动即报，而不是首次调用才 503）
    if name == "hunyuan":
        ensure_hunyuan_sdk()

    factory = {
        "mock": MockProvider,
        "tripo": TripoProvider,
        "meshy": MeshyProvider,
        "hunyuan": HunyuanProvider,
        "tokenhub": TokenHubProvider,
        "custom": CustomProvider,
    }[name]
    provider = factory(settings)
    log.info("provider=%s 就绪", provider.name)
    return provider


def download_base(settings: Settings, request_base: str) -> str:
    """mock 拼下载直链用：优先 PUBLIC_BASE_URL，其次请求自身的 base。"""
    return settings.public_base_url or request_base.rstrip("/")
