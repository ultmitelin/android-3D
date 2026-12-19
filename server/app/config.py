"""环境变量配置。

约束（与 AI_PROXY.md 一致）：仓库里不出现任何真实密钥。
所有敏感值只从环境变量或同目录的 `.env` 读取；`.env` 已被 .gitignore 排除。
"""
from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

# server/app/config.py -> server/app -> server -> 仓库根
SERVER_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = SERVER_DIR.parent

try:  # .env 只是便利，缺失时不影响启动
    from dotenv import load_dotenv

    load_dotenv(SERVER_DIR / ".env")
except Exception:  # pragma: no cover - python-dotenv 未安装时静默跳过
    pass


def _str(name: str, default: str = "") -> str:
    return (os.environ.get(name) or default).strip()


def _int(name: str, default: int) -> int:
    try:
        return int(_str(name) or default)
    except ValueError:
        return default


def _float(name: str, default: float) -> float:
    try:
        return float(_str(name) or default)
    except ValueError:
        return default


def _bool(name: str, default: bool) -> bool:
    raw = _str(name).lower()
    if not raw:
        return default
    return raw in ("1", "true", "yes", "y", "on")


@dataclass(frozen=True)
class Settings:
    # ---------- 代理自身 ----------
    #: App 端填写的「访问令牌」。为空表示允许匿名（仅限本地联调，启动会打警告）。
    proxy_token: str = _str("PROXY_TOKEN")
    #: mock / tripo / meshy / hunyuan / custom
    provider: str = _str("PROVIDER", "mock").lower()
    #: 对外可访问的根地址，用于给 mock 拼下载直链；留空则用请求自身的 base url。
    public_base_url: str = _str("PUBLIC_BASE_URL").rstrip("/")
    db_path: str = _str("DB_PATH", str(SERVER_DIR / "data" / "tasks.db"))
    #: 同一个任务两次真正访问上游的最小间隔（秒）。App 每 2 秒轮询一次，
    #: 略小于它即可透传，又能防止重复请求把上游配额打满。
    upstream_min_interval: float = _float("UPSTREAM_MIN_INTERVAL", 1.5)
    #: 任务保留时长（秒），过期自动清理，避免 SQLite 无限增长。
    task_ttl_seconds: int = _int("TASK_TTL_SECONDS", 86_400)
    #: 连续多少次轮询上游失败后，判定任务失败（网络抖动时不要立刻失败）。
    max_poll_failures: int = _int("MAX_POLL_FAILURES", 5)

    # ---------- mock（无需任何厂商账号） ----------
    #: 默认直接复用 App 仓库里的内置模型，省去自己准备 .glb
    mock_model_path: str = _str(
        "MOCK_MODEL_PATH",
        str(REPO_ROOT / "app/src/main/assets/bundled_models/hunyuan3d.glbdat"),
    )
    mock_delay_seconds: float = _float("MOCK_DELAY_SECONDS", 8.0)

    # ---------- Tripo ----------
    tripo_api_key: str = _str("TRIPO_API_KEY")
    tripo_base_url: str = _str("TRIPO_BASE_URL", "https://api.tripo3d.ai").rstrip("/")
    #: 留空则不传 model_version，由服务端使用默认模型
    tripo_model_version: str = _str("TRIPO_MODEL_VERSION")

    # ---------- Meshy ----------
    meshy_api_key: str = _str("MESHY_API_KEY")
    meshy_base_url: str = _str("MESHY_BASE_URL", "https://api.meshy.ai").rstrip("/")
    #: preview 只出一版网格，速度快、消耗低，足以跑通全链路
    meshy_mode: str = _str("MESHY_MODE", "preview")

    # ---------- 腾讯混元 3D（官方 SDK：tencentcloud.ai3d） ----------
    # 注意：混元生 3D 属于 ai3d 产品线，不是 hunyuan 对话产品线。
    hunyuan_secret_id: str = _str("HUNYUAN_SECRET_ID")
    hunyuan_secret_key: str = _str("HUNYUAN_SECRET_KEY")
    hunyuan_region: str = _str("HUNYUAN_REGION", "ap-guangzhou")
    hunyuan_endpoint: str = _str("HUNYUAN_ENDPOINT", "https://ai3d.tencentcloudapi.com")
    #: rapid（快、便宜）或 pro（可指定面数 / 生成类型 / 模型版本）
    hunyuan_mode: str = _str("HUNYUAN_MODE", "rapid").lower()
    #: 仅 pro 生效：混元生 3D 模型版本，可选 3.0 / 3.1；留空用服务端默认
    hunyuan_model: str = _str("HUNYUAN_MODEL")
    #: 是否生成 PBR 材质（App 只做展示，开 PBR 观感更好）
    hunyuan_enable_pbr: bool = _bool("HUNYUAN_ENABLE_PBR", True)
    #: 仅 pro 生效：面数，3000~1500000；0 表示不传（服务端默认 500000）
    hunyuan_face_count: int = _int("HUNYUAN_FACE_COUNT", 0)

    # ---------- TokenHub / MaaS 聚合网关（最好接，推荐） ----------
    # 只要一个网关密钥，不用 SecretId/SecretKey，也不用 TC3 签名。
    tokenhub_api_key: str = _str("TOKENHUB_API_KEY")
    tokenhub_base_url: str = _str(
        "TOKENHUB_BASE_URL", "https://tokenhub.tencentmaas.com"
    ).rstrip("/")
    #: 默认模型；App 里填的「模型标识」会覆盖它
    tokenhub_model: str = _str("TOKENHUB_MODEL", "hy-3d-3.1")
    #: 图生 3D 的图片字段名。公开文档里没找到确切名字，做成可配置：
    #: 常见取值 image_base64 / image / image_url。上游报未知字段时改这里。
    tokenhub_image_field: str = _str("TOKENHUB_IMAGE_FIELD", "image_base64")
    #: 部分网关要求 data:image/png;base64,... 前缀
    tokenhub_image_data_url: bool = _bool("TOKENHUB_IMAGE_DATA_URL", False)
    #: 上传图片字节数上限（混元限制 8MB，base64 后约 6MB 原图）
    image_max_bytes: int = _int("IMAGE_MAX_BYTES", 8 * 1024 * 1024)

    # ---------- 自建模型服务 ----------
    custom_base_url: str = _str("CUSTOM_BASE_URL").rstrip("/")
    custom_token: str = _str("CUSTOM_TOKEN")

    mock_enabled: bool = field(init=False, default=True)

    def require(self, value: str, name: str) -> None:
        """启动 / 调用前的前置校验，错误信息直接面向部署者。"""
        if not value:
            raise RuntimeError(f"缺少环境变量 {name}（当前 PROVIDER={self.provider} 需要它）")
