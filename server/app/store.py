"""任务持久化（SQLite，标准库）。

为什么需要持久化：App 每 2 秒轮询一次，而任务至少要存活几分钟；
进程重启 / 多 worker 部署时，内存字典会让轮询直接 404。SQLite 单文件足够薄，
WAL 模式下并发读写也没问题。
"""
from __future__ import annotations

import os
import sqlite3
import time
import uuid
from contextlib import contextmanager
from typing import Any, Iterator, Optional

from .config import Settings
from .providers import FAILED, SUCCEEDED, Snapshot

_SCHEMA = """
CREATE TABLE IF NOT EXISTS tasks (
    task_id      TEXT PRIMARY KEY,
    provider     TEXT NOT NULL,
    upstream_id  TEXT NOT NULL,
    prompt       TEXT NOT NULL,
    format       TEXT NOT NULL,
    model_hint   TEXT,
    status       TEXT NOT NULL,
    progress     REAL,
    model_url    TEXT,
    name         TEXT,
    error        TEXT,
    failures     INTEGER NOT NULL DEFAULT 0,
    created_at   REAL NOT NULL,
    updated_at   REAL NOT NULL,
    polled_at    REAL NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_tasks_created ON tasks(created_at);
"""


def _connect(settings: Settings) -> sqlite3.Connection:
    path = settings.db_path
    parent = os.path.dirname(os.path.abspath(path))
    if parent:
        os.makedirs(parent, exist_ok=True)
    conn = sqlite3.connect(path, timeout=10.0)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("PRAGMA busy_timeout=5000")
    return conn


@contextmanager
def _db(settings: Settings) -> Iterator[sqlite3.Connection]:
    conn = _connect(settings)
    try:
        with conn:
            yield conn
    finally:
        conn.close()


def init_db(settings: Settings) -> None:
    with _db(settings) as conn:
        conn.executescript(_SCHEMA)


def _row(row: Optional[sqlite3.Row]) -> Optional[dict[str, Any]]:
    return dict(row) if row is not None else None


def create_task(
    settings: Settings,
    provider: str,
    upstream_id: str,
    prompt: str,
    fmt: str,
    model_hint: Optional[str],
) -> dict[str, Any]:
    now = time.time()
    task_id = uuid.uuid4().hex
    with _db(settings) as conn:
        conn.execute(
            "INSERT INTO tasks (task_id, provider, upstream_id, prompt, format, model_hint,"
            " status, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
            (task_id, provider, upstream_id, prompt, fmt, model_hint, "queued", now, now),
        )
        # 顺手清理过期任务，避免表无限增长（每次提交只做一次，成本可忽略）
        conn.execute(
            "DELETE FROM tasks WHERE created_at < ?", (now - settings.task_ttl_seconds,)
        )
        row = conn.execute("SELECT * FROM tasks WHERE task_id = ?", (task_id,)).fetchone()
    return _row(row) or {}


def get_task(settings: Settings, task_id: str) -> Optional[dict[str, Any]]:
    with _db(settings) as conn:
        row = conn.execute("SELECT * FROM tasks WHERE task_id = ?", (task_id,)).fetchone()
    return _row(row)


def touch(settings: Settings, task_id: str, failures: Optional[int] = None) -> None:
    with _db(settings) as conn:
        if failures is None:
            conn.execute(
                "UPDATE tasks SET polled_at = ? WHERE task_id = ?", (time.time(), task_id)
            )
        else:
            conn.execute(
                "UPDATE tasks SET polled_at = ?, failures = ? WHERE task_id = ?",
                (time.time(), failures, task_id),
            )


def apply_snapshot(
    settings: Settings, task_id: str, snapshot: Snapshot, default_name: str = ""
) -> dict[str, Any]:
    """把上游状态落库。终态（succeeded/failed）之后不再被后续轮询覆盖。"""
    now = time.time()
    name = (snapshot.name or "").strip() or default_name
    with _db(settings) as conn:
        current = conn.execute(
            "SELECT status FROM tasks WHERE task_id = ?", (task_id,)
        ).fetchone()
        if current is not None and current["status"] in (SUCCEEDED, FAILED):
            row = conn.execute("SELECT * FROM tasks WHERE task_id = ?", (task_id,)).fetchone()
            return _row(row) or {}

        conn.execute(
            "UPDATE tasks SET status = ?, progress = ?, model_url = ?, name = ?, error = ?,"
            " failures = 0, polled_at = ?, updated_at = ? WHERE task_id = ?",
            (
                snapshot.status,
                snapshot.progress,
                snapshot.model_url,
                name or None,
                snapshot.error,
                now,
                now,
                task_id,
            ),
        )
        row = conn.execute("SELECT * FROM tasks WHERE task_id = ?", (task_id,)).fetchone()
    return _row(row) or {}


def fail_task(settings: Settings, task_id: str, message: str) -> dict[str, Any]:
    now = time.time()
    with _db(settings) as conn:
        conn.execute(
            "UPDATE tasks SET status = ?, error = ?, polled_at = ?, updated_at = ?"
            " WHERE task_id = ?",
            (FAILED, message, now, now, task_id),
        )
        row = conn.execute("SELECT * FROM tasks WHERE task_id = ?", (task_id,)).fetchone()
    return _row(row) or {}


def to_payload(task: dict[str, Any]) -> dict[str, Any]:
    """转成 AI_PROXY.md 约定的响应体。空值一律省略，避免客户端把 null 当数据。"""
    payload: dict[str, Any] = {"status": task.get("status") or FAILED}
    progress = task.get("progress")
    if progress is not None:
        payload["progress"] = round(float(progress), 4)
    if task.get("model_url"):
        payload["modelUrl"] = task["model_url"]
    if task.get("name"):
        payload["name"] = task["name"]
    if task.get("error"):
        payload["error"] = task["error"]
    return payload
