"""构建标准库向量索引：一条标准一个向量，不切分。

用法: .venv\\Scripts\\python.exe -m scripts.build_index
"""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import numpy as np  # noqa: E402
from sqlalchemy import select  # noqa: E402

from app.config import get_settings  # noqa: E402
from app.db import SessionLocal  # noqa: E402
from app.models import CheckStandard  # noqa: E402
from app.retrieval.embedder import create_embedder  # noqa: E402
from app.retrieval.hybrid import standard_document_text  # noqa: E402
from app.retrieval.index import VectorIndex  # noqa: E402


def main() -> None:
    settings = get_settings()
    embedder = create_embedder(settings)
    with SessionLocal() as session:
        standards = list(session.scalars(select(CheckStandard).order_by(CheckStandard.seq)).all())
    if not standards:
        print("标准库为空，请先执行 python -m scripts.etl")
        return
    ids = np.array([s.seq for s in standards], dtype=np.int64)
    docs = [standard_document_text(s) for s in standards]
    vectors = embedder.embed_documents(docs)
    index = VectorIndex(ids=ids, vectors=vectors, backend=embedder.name)
    path = index.save(backend=embedder.name)
    print(f"向量索引已生成：{index.size} 条 × {vectors.shape[1]} 维，后端 {embedder.name}，文件 {path}")


if __name__ == "__main__":
    main()