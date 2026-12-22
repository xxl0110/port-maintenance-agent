"""向量化与混合检索单元测试。"""
import numpy as np

from app.retrieval.embedder import HashEmbedder
from app.retrieval.synonyms import expand_related_terms, extract_device_codes, extract_terms


def test_hash_embedder_stable_and_normalized():
    emb = HashEmbedder()
    a1 = emb.embed_documents(["堵料开关缺失"])[0]
    a2 = emb.embed_documents(["堵料开关缺失"])[0]
    b = emb.embed_documents(["保护开关有效性检查"])[0]
    q = emb.embed_query("堵料开关缺失")
    assert a1.shape == (emb.dim,)
    assert q.shape == (emb.dim,)
    assert np.allclose(a1, a2)
    assert not np.allclose(a1, b)
    assert abs(float(np.linalg.norm(a1)) - 1.0) < 1e-5
    assert abs(float(np.linalg.norm(q)) - 1.0) < 1e-5


def test_synonym_and_term_extraction():
    terms = extract_terms("SL8 接力尾车北侧下方堵料开关缺失")
    assert "堵料" in terms
    assert "堵料开关" in terms or "堵料" in terms
    expanded = expand_related_terms("堵料开关")
    assert any(t in expanded for t in ("堵料", "保护开关", "开关"))
    assert extract_device_codes("SL8 和 CD1 以及 HH00-SC00-ZC00-030-01") == ["SL8", "CD1"]


def test_hybrid_search_standard_search(retriever):
    result = retriever.search(keyword="保护开关", equipment_type="装船机", major="电气", top_k=5)
    items = result["items"]
    assert len(items) == 5
    assert result["keyword_direct_hits"] > 0
    assert items[0]["seq"] == 588
    assert "保护开关" in items[0]["inspect_item"]
    assert all(it["equipment_type"] == "装船机" for it in items)
    assert all(it["inspect_major"] == "电气" for it in items)
    scores = [it["score"] for it in items]
    assert scores == sorted(scores, reverse=True)


def test_hybrid_search_expanded_when_no_direct_hit(retriever):
    result = retriever.search(keyword="堵料开关", equipment_type="装船机", top_k=3)
    assert result["keyword_direct_hits"] == 0
    assert result["keyword_expanded_hits"] >= 1
    assert len(result["items"]) == 3
    assert result["items"][0]["inspect_item"] == "保护开关有效性检查"