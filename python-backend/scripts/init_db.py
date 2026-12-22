"""初始化数据库：建库 + 建表（幂等，可重复执行）。

用法: .venv\\Scripts\\python.exe -m scripts.init_db
"""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import pymysql  # noqa: E402
from sqlalchemy import text  # noqa: E402

from app.config import get_settings  # noqa: E402
from app.db import Base, engine  # noqa: E402
from app import models  # noqa: E402,F401  # 触发模型注册


def ensure_database(settings) -> None:
    conn = pymysql.connect(
        host=settings.mysql_host,
        port=settings.mysql_port,
        user=settings.mysql_user,
        password=settings.mysql_password,
        charset="utf8mb4",
        autocommit=True,
    )
    try:
        with conn.cursor() as cur:
            cur.execute(
                f"CREATE DATABASE IF NOT EXISTS `{settings.mysql_database}` "
                "DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
            )
    finally:
        conn.close()


def main() -> None:
    settings = get_settings()
    ensure_database(settings)
    Base.metadata.create_all(bind=engine)
    with engine.connect() as conn:
        tables = [r[0] for r in conn.execute(text("SHOW TABLES"))]
    print(f"数据库 {settings.mysql_database} 就绪，共 {len(tables)} 张表：{', '.join(tables)}")


if __name__ == "__main__":
    main()