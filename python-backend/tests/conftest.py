"""pytest 共享夹具：真实 MySQL 业务库 + 已构建的标准向量索引。"""
from __future__ import annotations

import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from fastapi.testclient import TestClient  # noqa: E402

from app.db import SessionLocal  # noqa: E402
from app.main import create_app  # noqa: E402
from app.retrieval.embedder import HashEmbedder  # noqa: E402
from app.retrieval.hybrid import StandardRetriever  # noqa: E402
from app.retrieval.index import VectorIndex  # noqa: E402


@pytest.fixture(scope="session")
def client():
    app = create_app()
    with TestClient(app) as c:
        yield c


@pytest.fixture(scope="session")
def retriever():
    index = VectorIndex.load()
    assert index is not None and index.size > 0, "标准向量索引不存在，请先执行 python -m scripts.build_index"
    return StandardRetriever(SessionLocal, HashEmbedder(), index)


@pytest.fixture()
def db():
    session = SessionLocal()
    try:
        yield session
    finally:
        session.close()