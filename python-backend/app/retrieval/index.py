"""本地向量索引：把 611 条标准条款的向量持久化为单个 npz，启动时毫米级加载。"""
from __future__ import annotations

import json
from pathlib import Path

import numpy as np

from app.config import BASE_DIR

DEFAULT_INDEX_DIR = BASE_DIR / "data" / "index"
INDEX_FILE = "standard_index.npz"
META_FILE = "standard_meta.json"


class VectorIndex:
    def __init__(self, ids: np.ndarray, vectors: np.ndarray, backend: str = "hash-ngram"):
        self.ids = ids.astype(np.int64)
        self.vectors = vectors.astype(np.float32)
        self.backend = backend

    @property
    def size(self) -> int:
        return int(self.ids.shape[0])

    @classmethod
    def load(cls, index_dir: Path | str = DEFAULT_INDEX_DIR) -> "VectorIndex | None":
        index_path = Path(index_dir) / INDEX_FILE
        meta_path = Path(index_dir) / META_FILE
        if not index_path.exists():
            return None
        data = np.load(index_path)
        backend = "hash-ngram"
        if meta_path.exists():
            backend = json.loads(meta_path.read_text(encoding="utf-8")).get("backend", backend)
        return cls(ids=data["ids"], vectors=data["vectors"], backend=backend)

    def save(self, index_dir: Path | str = DEFAULT_INDEX_DIR, backend: str = "hash-ngram") -> Path:
        index_dir = Path(index_dir)
        index_dir.mkdir(parents=True, exist_ok=True)
        np.savez_compressed(index_dir / INDEX_FILE, ids=self.ids, vectors=self.vectors)
        (index_dir / META_FILE).write_text(
            json.dumps({"size": self.size, "dim": int(self.vectors.shape[1]), "backend": backend}, ensure_ascii=False),
            encoding="utf-8",
        )
        return index_dir / INDEX_FILE

    def search(self, query_vec: np.ndarray, top_k: int = 20, allowed_ids: set[int] | None = None) -> list[tuple[int, float]]:
        """余弦相似度检索（向量已 L2 归一，点积即余弦）。"""
        if self.size == 0:
            return []
        scores = self.vectors @ query_vec.astype(np.float32)
        if allowed_ids is not None:
            mask = np.array([int(i) in allowed_ids for i in self.ids])
            scores = np.where(mask, scores, -1.0)
        k = min(top_k, self.size)
        top_idx = np.argpartition(-scores, k - 1)[:k]
        top_idx = top_idx[np.argsort(-scores[top_idx])]
        return [(int(self.ids[i]), float(scores[i])) for i in top_idx if scores[i] > -1.0]