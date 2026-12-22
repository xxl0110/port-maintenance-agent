"""文本向量化。

默认使用本地 HashEmbedder（字符 1~3-gram 特征哈希 + 同义扩展），不依赖网络与外部模型，
保证断网答辩环境也能完成「语义召回」；配置 EMBEDDING_PROVIDER=openai 可切换为远程 Embedding。
"""
from __future__ import annotations

import hashlib
import re

import numpy as np

from app.config import Settings
from app.retrieval.synonyms import build_query_text

_SPACE_RE = re.compile(r"\s+")
_PUNCT_RE = re.compile(r"[^\w\u4e00-\u9fff]+", re.UNICODE)


def _normalize(text: str) -> str:
    text = (text or "").lower().replace("\u3000", " ")
    text = _PUNCT_RE.sub(" ", text)
    return _SPACE_RE.sub(" ", text).strip()


class HashEmbedder:
    """确定性特征哈希向量化：对字符 1/2/3-gram 做带符号哈希，L2 归一。"""

    name = "hash-ngram"

    def __init__(self, dim: int = 384):
        self.dim = dim

    def _embed_one(self, text: str) -> np.ndarray:
        vec = np.zeros(self.dim, dtype=np.float32)
        norm = _normalize(text)
        if not norm:
            return vec
        # 特征 -> 权重：单字 0.5，二元 1.0，三元 2.0；连续中文段内取 n-gram
        for run in norm.split(" "):
            n = len(run)
            for ch in run:
                self._accumulate(vec, f"u:{ch}", 0.5)
            for i in range(n - 1):
                self._accumulate(vec, f"b:{run[i:i + 2]}", 1.0)
            for i in range(n - 2):
                self._accumulate(vec, f"t:{run[i:i + 3]}", 2.0)
        norm_val = float(np.linalg.norm(vec))
        if norm_val > 0:
            vec /= norm_val
        return vec

    def _accumulate(self, vec: np.ndarray, feature: str, weight: float) -> None:
        digest = hashlib.blake2b(feature.encode("utf-8"), digest_size=8).digest()
        value = int.from_bytes(digest, "little")
        idx = value % self.dim
        sign = 1.0 if (value >> 32) & 1 else -1.0
        vec[idx] += sign * weight

    def embed_documents(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self.dim), dtype=np.float32)
        return np.vstack([self._embed_one(t) for t in texts]).astype(np.float32)

    def embed_query(self, text: str) -> np.ndarray:
        return self._embed_one(build_query_text(text))


class OpenAIEmbedder:
    """OpenAI 兼容 Embedding 接口（可选）。"""

    name = "openai-embedding"

    def __init__(self, settings: Settings):
        from openai import OpenAI

        self.dim = settings.embedding_dim
        self.model = settings.embedding_model
        self.client = OpenAI(
            api_key=settings.embedding_api_key,
            base_url=settings.embedding_base_url or None,
            timeout=settings.llm_timeout_seconds,
        )

    def embed_documents(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self.dim), dtype=np.float32)
        resp = self.client.embeddings.create(model=self.model, input=texts)
        vectors = np.array([d.embedding for d in resp.data], dtype=np.float32)
        norms = np.linalg.norm(vectors, axis=1, keepdims=True)
        norms[norms == 0] = 1.0
        return vectors / norms

    def embed_query(self, text: str) -> np.ndarray:
        return self.embed_documents([text])[0]


def create_embedder(settings: Settings):
    if settings.embedding_provider == "openai" and settings.embedding_api_key and settings.embedding_model:
        return OpenAIEmbedder(settings)
    return HashEmbedder(dim=settings.embedding_dim)