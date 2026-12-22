"""混合检索：关键词（同义扩展 + SQL LIKE 打分） + 向量召回 + 融合重排。"""
from __future__ import annotations

import logging
from collections.abc import Callable

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.models import CheckStandard
from app.retrieval.index import VectorIndex
from app.retrieval.synonyms import SYNONYM_GROUPS, extract_terms, expand_related_terms

logger = logging.getLogger(__name__)

_KEYWORD_WEIGHT = 0.50
_VECTOR_WEIGHT = 0.50
_FIELD_WEIGHTS = {"part": 3.0, "item": 3.0, "text": 1.0, "type": 1.0, "major": 0.5}

# 同义组/相关扩展词权重高于 n-gram 兜底词
_PRIORITY_TERMS: set[str] = {t for group in SYNONYM_GROUPS for t in group}


def standard_document_text(std: CheckStandard) -> str:
    """用于向量化的条款文本：部位 + 项目 + 标准 + 类型 + 专业。"""
    parts = [
        std.equipment_type or "",
        std.equipment_name or "",
        std.inspect_part or "",
        std.inspect_item or "",
        std.inspect_major or "",
        std.standard_text or "",
    ]
    return " ".join(p for p in parts if p)


class StandardRetriever:
    def __init__(
        self,
        session_factory: Callable[[], Session],
        embedder,
        index: VectorIndex | None = None,
    ):
        self.session_factory = session_factory
        self.embedder = embedder
        self.index = index
        if index is not None and index.backend != embedder.name:
            logger.warning("向量索引后端 %s 与当前 Embedder %s 不一致，已忽略索引", index.backend, embedder.name)
            self.index = None

    def search(
        self,
        keyword: str,
        equipment_type: str | None = None,
        major: str | None = None,
        equipment_name: str | None = None,
        top_k: int = 5,
    ) -> dict:
        q = (keyword or "").strip()
        terms = extract_terms(q)
        with self.session_factory() as session:
            all_rows = list(session.scalars(select(CheckStandard)).all())

        # 检索范围：优先 设备类型 + 专业；无结果时自动放宽
        scoped = all_rows
        if equipment_type:
            by_type = [r for r in scoped if r.equipment_type == equipment_type]
            if by_type:
                scoped = by_type
        if major:
            by_major = [r for r in scoped if r.inspect_major == major]
            if by_major:
                scoped = by_major
        scoped_seqs = {r.seq for r in scoped}

        # 原始关键词直接命中数（同义扩展之前，全库）
        direct_hits = self._count_direct_hits(all_rows, q)
        # 同义扩展后的命中数
        keyword_scored = self._keyword_score(scoped, terms)

        # 向量召回
        vector_scores: dict[int, float] = {}
        if self.index is not None and q:
            qvec = self.embedder.embed_query(q)
            for seq, score in self.index.search(qvec, top_k=40, allowed_ids=scoped_seqs):
                vector_scores[seq] = score

        max_kw = max((s for _, s in keyword_scored), default=0.0) or 1.0
        kw_map = dict(keyword_scored)
        row_map = {r.seq: r for r in scoped}

        candidates = set(kw_map) | set(vector_scores)
        results = []
        for seq in candidates:
            row = row_map.get(seq)
            if row is None:
                continue
            kw_norm = kw_map.get(seq, 0.0) / max_kw
            vec = max(0.0, vector_scores.get(seq, 0.0))
            score = _KEYWORD_WEIGHT * kw_norm + _VECTOR_WEIGHT * vec
            # 软加权：同名设备、同专业
            if equipment_name and row.equipment_name == equipment_name:
                score += 0.06
            if major and row.inspect_major == major:
                score += 0.04
            in_kw, in_vec = seq in kw_map, seq in vector_scores
            match = "hybrid" if in_kw and in_vec else ("keyword" if in_kw else "semantic")
            results.append((score, row, match, in_kw, in_vec))

        results.sort(key=lambda x: (-x[0], x[1].seq))
        top = results[:top_k]
        items = []
        for score, row, match, in_kw, in_vec in top:
            items.append(
                {
                    "seq": row.seq,
                    "equipment_type": row.equipment_type,
                    "equipment_name": row.equipment_name,
                    "inspect_part": row.inspect_part,
                    "inspect_item": row.inspect_item or row.inspect_part,
                    "standard_text": row.standard_text,
                    "inspect_major": row.inspect_major,
                    "cycle": self._format_cycle(row),
                    "score": round(float(score), 4),
                    "keyword_score": round(float(kw_map.get(row.seq, 0.0)), 3),
                    "vector_score": round(float(vector_scores.get(row.seq, 0.0)), 4),
                    "match": match,
                    "matched_terms": self._matched_terms(row, terms)[:6],
                }
            )

        return {
            "query": q,
            "expanded_terms": terms[:12],
            "related_terms": expand_related_terms(q),
            "scope": {
                "equipment_type": equipment_type,
                "major": major,
                "candidate_count": len(scoped),
            },
            "keyword_direct_hits": direct_hits,
            "keyword_expanded_hits": len(keyword_scored),
            "semantic_hits": len(vector_scores),
            "items": items,
        }

    @staticmethod
    def _format_cycle(row: CheckStandard) -> str:
        if row.cycle_value and row.cycle_unit:
            return f"{row.cycle_value}{row.cycle_unit}"
        return "—"

    @staticmethod
    def _count_direct_hits(rows: list[CheckStandard], q: str) -> int:
        if not q:
            return 0
        # 长问句取前 12 个字符无意义，直接按原串检查（短关键词场景最有意义）
        probe = q if len(q) <= 24 else q[:24]
        count = 0
        for row in rows:
            haystack = " ".join(
                filter(None, [row.inspect_part, row.inspect_item, row.standard_text, row.equipment_type])
            )
            if probe and probe in haystack:
                count += 1
        return count

    @staticmethod
    def _matched_terms(row: CheckStandard, terms: list[str]) -> list[str]:
        haystack = " ".join(
            filter(
                None,
                [row.inspect_part, row.inspect_item, row.standard_text, row.inspect_major, row.equipment_type],
            )
        )
        return [t for t in terms if t and t in haystack]

    def _keyword_score(self, rows: list[CheckStandard], terms: list[str]) -> list[tuple[int, float]]:
        if not rows or not terms:
            return []
        scored: list[tuple[int, float]] = []
        for row in rows:
            fields = {
                "part": row.inspect_part or "",
                "item": row.inspect_item or "",
                "text": row.standard_text or "",
                "type": row.equipment_type or "",
                "major": row.inspect_major or "",
            }
            total = 0.0
            hit_terms: set[str] = set()
            for term in terms:
                base = 2.0 if (term in _PRIORITY_TERMS or term in expand_related_terms(row.inspect_part or "")) else 1.0
                for field, weight in _FIELD_WEIGHTS.items():
                    if term in fields[field]:
                        total += base * weight
                        hit_terms.add(term)
                        break
                if term in hit_terms:
                    # 同一条款不因同一词在多字段重复出现而暴涨
                    continue
            if total > 0:
                # 命中词种类越多越可信 + 少量多样性奖励
                total += len(hit_terms) * 1.5
                scored.append((row.seq, total))
        scored.sort(key=lambda x: -x[1])
        return scored