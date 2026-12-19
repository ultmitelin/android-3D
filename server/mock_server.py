"""零依赖 mock 代理：只用 Python 标准库，不需要 pip install 任何东西。

用途：先确认「App ←→ 代理 ←→ 下载入库」这条链路通，再去接真实厂商。

    python mock_server.py --port 8000 --token dev-token

它会：
  · POST /v1/3d/generations        返回随机 taskId
  · GET  /v1/3d/generations/{id}   按时间推进 queued → running → succeeded
  · GET  /demo.glb                 直接把一个真实 .glb 吐出去（默认用 App 仓库里的内置模型）

真正的生产部署请用 app/main.py（FastAPI 版），它带持久化、上游适配与节流。
"""
from __future__ import annotations

import argparse
import json
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

TASKS: dict[str, float] = {}
REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_GLB = REPO_ROOT / "app/src/main/assets/bundled_models/hunyuan3d.glbdat"

ARGS = argparse.Namespace(
    port=8000,
    token="",
    glb=str(DEFAULT_GLB),
    delay=8.0,
    public_base="",
)


def _json(handler: BaseHTTPRequestHandler, code: int, payload: dict) -> None:
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    handler.send_response(code)
    handler.send_header("Content-Type", "application/json; charset=utf-8")
    handler.send_header("Content-Length", str(len(body)))
    handler.end_headers()
    handler.wfile.write(body)


class Handler(BaseHTTPRequestHandler):
    server_version = "3DCompareMock/1.0"

    def log_message(self, fmt: str, *args) -> None:  # noqa: A003 - 基类签名
        print(f"[mock] {self.address_string()} {fmt % args}")

    # ---------------------------------------------------------------- helpers
    def _authorized(self) -> bool:
        if not ARGS.token:
            return True
        return self.headers.get("Authorization", "").strip() == f"Bearer {ARGS.token}"

    def _base(self) -> str:
        if ARGS.public_base:
            return ARGS.public_base.rstrip("/")
        host = self.headers.get("Host") or f"127.0.0.1:{ARGS.port}"
        return f"http://{host}"

    # -------------------------------------------------------------------- GET
    def do_GET(self) -> None:  # noqa: N802 - 基类命名
        if self.path == "/healthz":
            return _json(self, 200, {"ok": True, "provider": "mock"})

        if self.path == "/demo.glb":
            path = Path(ARGS.glb)
            if not path.is_file():
                return _json(self, 404, {"error": f"示例模型不存在：{path}"})
            data = path.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", "model/gltf-binary")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return

        if self.path.startswith("/v1/3d/generations/"):
            if not self._authorized():
                return _json(self, 401, {"error": "访问令牌无效"})
            task_id = self.path.rsplit("/", 1)[-1]
            started = TASKS.get(task_id)
            if started is None:
                return _json(self, 404, {"error": "任务不存在或已过期"})

            elapsed = time.time() - started
            progress = min(1.0, elapsed / max(1.0, ARGS.delay))
            if progress < 0.15:
                return _json(self, 200, {"status": "queued"})
            if progress < 1.0:
                return _json(self, 200, {"status": "running", "progress": round(progress, 3)})
            return _json(
                self,
                200,
                {
                    "status": "succeeded",
                    "progress": 1.0,
                    "modelUrl": self._base() + "/demo.glb",
                    "name": "示例模型（mock）",
                },
            )

        return _json(self, 404, {"error": "not found"})

    # ------------------------------------------------------------------- POST
    def do_POST(self) -> None:  # noqa: N802 - 基类命名
        if self.path != "/v1/3d/generations":
            return _json(self, 404, {"error": "not found"})
        if not self._authorized():
            return _json(self, 401, {"error": "访问令牌无效"})

        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b"{}"
        try:
            body = json.loads(raw or b"{}")
        except ValueError:
            return _json(self, 400, {"error": "请求体不是合法 JSON"})
        if not str(body.get("prompt", "")).strip():
            return _json(self, 400, {"error": "prompt 不能为空"})

        task_id = uuid.uuid4().hex[:12]
        TASKS[task_id] = time.time()
        return _json(self, 200, {"taskId": task_id})


def main() -> None:
    parser = argparse.ArgumentParser(description="3DCompare AI 3D 代理 mock")
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--token", default="", help="访问令牌；留空允许匿名")
    parser.add_argument("--glb", default=str(DEFAULT_GLB), help="demo.glb 使用的模型文件")
    parser.add_argument("--delay", type=float, default=8.0, help="假任务总耗时（秒）")
    parser.add_argument("--public-base", default="", help="对外根地址，用于拼下载直链")
    parser.parse_args(namespace=ARGS)

    if not Path(ARGS.glb).is_file():
        print(f"[mock] 警告：示例模型不存在 {ARGS.glb}，/demo.glb 会返回 404")

    server = ThreadingHTTPServer(("0.0.0.0", ARGS.port), Handler)
    print(f"[mock] 监听 :{ARGS.port}  token={'on' if ARGS.token else 'off'}  glb={ARGS.glb}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n[mock] 已停止")


if __name__ == "__main__":
    main()
