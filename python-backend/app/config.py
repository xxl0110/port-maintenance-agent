"""应用配置：全部通过环境变量或 .env 注入，不把密钥写进代码。"""
from __future__ import annotations

from functools import lru_cache
from pathlib import Path
from urllib.parse import quote_plus

from pydantic_settings import BaseSettings, SettingsConfigDict

BASE_DIR = Path(__file__).resolve().parent.parent


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=BASE_DIR / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = "港口设备检修智能体"
    app_version: str = "1.0.0"
    app_env: str = "dev"

    # MySQL
    mysql_host: str = "127.0.0.1"
    mysql_port: int = 3306
    mysql_user: str = "root"
    mysql_password: str = ""
    mysql_database: str = "port_maintenance"

    # Redis
    redis_url: str = "redis://127.0.0.1:6379/0"
    session_ttl_seconds: int = 7200
    draft_ttl_seconds: int = 3600

    # 大模型（OpenAI 兼容协议：DeepSeek / 豆包方舟 / 通义等）
    llm_base_url: str = "https://api.deepseek.com/v1"
    llm_api_key: str = ""
    llm_model: str = "deepseek-chat"
    llm_timeout_seconds: float = 30.0
    llm_temperature: float = 0.1

    # 向量化：hash = 本地字符 n-gram 特征哈希（离线可用）；openai = 远程 Embedding
    embedding_provider: str = "hash"
    embedding_base_url: str = ""
    embedding_api_key: str = ""
    embedding_model: str = ""
    embedding_dim: int = 384

    # Agent
    agent_max_steps: int = 4
    agent_history_turns: int = 6
    cors_origins: str = "*"

    @property
    def admin_database_url(self) -> str:
        return (
            f"mysql+pymysql://{self.mysql_user}:{quote_plus(self.mysql_password)}"
            f"@{self.mysql_host}:{self.mysql_port}/?charset=utf8mb4"
        )

    @property
    def database_url(self) -> str:
        return (
            f"mysql+pymysql://{self.mysql_user}:{quote_plus(self.mysql_password)}"
            f"@{self.mysql_host}:{self.mysql_port}/{self.mysql_database}?charset=utf8mb4"
        )

    @property
    def cors_origin_list(self) -> list[str]:
        return [o.strip() for o in self.cors_origins.split(",") if o.strip()] or ["*"]


@lru_cache
def get_settings() -> Settings:
    return Settings()