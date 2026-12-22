"""Redis 会话记忆 + 工单草稿暂存。Redis 不可用时自动退化为进程内缓存，保证断网可演示。"""
from __future__ import annotations

import json
import logging
import threading
import time
from typing import Any

from app.config import Settings, get_settings

logger = logging.getLogger(__name__)


class Cache:
    def __init__(self, settings: Settings | None = None):
        self.settings = settings or get_settings()
        self._mem: dict[str, tuple[float, str]] = {}
        self._lock = threading.Lock()
        self.client = None
        self.backend = "memory"
        try:
            import redis

            client = redis.from_url(
                self.settings.redis_url,
                decode_responses=True,
                socket_connect_timeout=1.0,
                socket_timeout=1.0,
            )
            client.ping()
            self.client = client
            self.backend = "redis"
        except Exception as exc:  # noqa: BLE001
            logger.warning("Redis 不可用，会话记忆使用进程内缓存：%s", exc)

    # ---------- 基础读写 ----------
    def ping(self) -> bool:
        if self.client is not None:
            try:
                return bool(self.client.ping())
            except Exception:  # noqa: BLE001
                return False
        return True

    def get_json(self, key: str) -> Any | None:
        if self.client is not None:
            try:
                raw = self.client.get(key)
                return json.loads(raw) if raw else None
            except Exception as exc:  # noqa: BLE001
                logger.warning("Redis get 失败，降级为内存缓存：%s", exc)
                self.client = None
                self.backend = "memory"
        with self._lock:
            entry = self._mem.get(key)
            if not entry:
                return None
            expire_at, raw = entry
            if expire_at < time.time():
                self._mem.pop(key, None)
                return None
            return json.loads(raw)

    def set_json(self, key: str, value: Any, ttl: int) -> None:
        raw = json.dumps(value, ensure_ascii=False, default=str)
        if self.client is not None:
            try:
                self.client.setex(key, ttl, raw)
                return
            except Exception as exc:  # noqa: BLE001
                logger.warning("Redis set 失败，降级为内存缓存：%s", exc)
                self.client = None
                self.backend = "memory"
        with self._lock:
            self._mem[key] = (time.time() + ttl, raw)

    def delete(self, key: str) -> None:
        if self.client is not None:
            try:
                self.client.delete(key)
                return
            except Exception:  # noqa: BLE001
                self.client = None
                self.backend = "memory"
        with self._lock:
            self._mem.pop(key, None)

    # ---------- 会话记忆 ----------
    @staticmethod
    def _history_key(session_id: str) -> str:
        return f"pma:history:{session_id}"

    def get_history(self, session_id: str) -> list[dict[str, str]]:
        history = self.get_json(self._history_key(session_id))
        return history if isinstance(history, list) else []

    def append_history(self, session_id: str, user_message: str, assistant_message: str) -> None:
        max_messages = self.settings.agent_history_turns * 2
        history = self.get_history(session_id)
        history.extend(
            [
                {"role": "user", "content": user_message[:2000]},
                {"role": "assistant", "content": assistant_message[:4000]},
            ]
        )
        # 只保留最近 N 轮，且成对裁剪
        if len(history) > max_messages:
            history = history[-max_messages:]
            if history and history[0].get("role") == "assistant":
                history = history[1:]
        self.set_json(self._history_key(session_id), history, self.settings.session_ttl_seconds)

    def clear_history(self, session_id: str) -> None:
        self.delete(self._history_key(session_id))

    # ---------- 工单草稿 ----------
    @staticmethod
    def _draft_key(draft_id: str) -> str:
        return f"pma:draft:{draft_id}"

    def save_draft(self, draft_id: str, draft: dict[str, Any], ttl: int | None = None) -> None:
        self.set_json(self._draft_key(draft_id), draft, ttl or self.settings.draft_ttl_seconds)

    def load_draft(self, draft_id: str) -> dict[str, Any] | None:
        draft = self.get_json(self._draft_key(draft_id))
        return draft if isinstance(draft, dict) else None

    def delete_draft(self, draft_id: str) -> None:
        self.delete(self._draft_key(draft_id))