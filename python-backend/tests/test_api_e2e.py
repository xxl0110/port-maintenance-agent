"""HTTP 端到端测试：对话编排 → 轨迹 → 权限确认 → 工单落库 → 幂等。"""
from __future__ import annotations

import uuid

import pytest
from sqlalchemy import delete

from app.db import SessionLocal
from app.models import AgentTrace, WorkOrder


def _cleanup(session_id: str, draft_id: str | None, client):
    with SessionLocal() as db:
        db.execute(delete(WorkOrder).where(WorkOrder.session_id == session_id))
        db.execute(delete(AgentTrace).where(AgentTrace.session_id == session_id))
        db.commit()
    cache = client.app.state.cache
    cache.clear_history(session_id)
    if draft_id:
        cache.delete_draft(draft_id)


@pytest.fixture()
def session_id():
    return f"pytest-{uuid.uuid4().hex[:10]}"


def test_health_and_overview(client):
    health = client.get("/api/health").json()
    assert health["status"] == "ok"
    assert health["mysql"] is True
    assert health["vector_index_size"] == 611
    assert health["max_steps"] == 4

    overview = client.get("/api/overview").json()
    counts = overview["counts"]
    assert counts["equipment"] == 270
    assert counts["check_standard"] == 611
    assert counts["maintenance_order"] == 2900
    assert counts["fault_stat"] == 45


def test_demo_chain_and_work_order_confirmation(client, session_id):
    question = "SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？"
    resp = client.post(
        "/api/chat",
        json={"message": question, "session_id": session_id, "role": "点检员"},
    )
    assert resp.status_code == 200
    data = resp.json()
    draft_id = data["draft"]["draft_id"]
    try:
        assert data["intent"] == "work_order_draft"
        assert data["status"] == "ok"
        assert data["validation"] == {"passed": True, "issues": []}
        assert [s["tool"] for s in data["steps"]] == [
            "queryDevice",
            "searchStandard",
            "findSimilarOrders",
            "draftWorkOrder",
        ]
        assert all(s["ok"] for s in data["steps"])

        draft = data["draft"]
        assert draft["device_name"] == "SL8"
        assert draft["part_name"] == "接力尾车机构"
        assert draft["repair_level"] == "Ⅲ"
        assert draft["maintenance_level"] == "Ⅱ"
        assert draft["suggested_owner"] and draft["owner_no"]
        assert "28 小时" not in data["answer"] and f"建议负责人：{draft['suggested_owner']}" in data["answer"]
        assert "SL8 命中 2 条" in data["answer"]

        cite_types = [c["type"] for c in data["citations"]]
        assert cite_types.count("device") == 1
        assert cite_types.count("standard") == 3
        assert cite_types.count("order") == 2

        # 轨迹回放
        trace = client.get(f"/api/traces/{data['trace_id']}")
        assert trace.status_code == 200
        assert len(trace.json()["steps"]) == 4

        # 会话记忆
        history = client.get(f"/api/sessions/{session_id}/history").json()
        assert len(history["messages"]) == 2

        # 点检员无权确认
        denied = client.post(
            "/api/work-orders/confirm",
            json={"draft_id": draft_id, "confirmed_by": "点检员（网页端）", "role": "点检员"},
        )
        assert denied.status_code == 403
        assert "仅班组长或管理员" in denied.json()["detail"]

        # 班组长确认落库
        confirmed = client.post(
            "/api/work-orders/confirm",
            json={"draft_id": draft_id, "confirmed_by": "班组长（网页端）", "role": "班组长"},
        )
        assert confirmed.status_code == 200
        order = confirmed.json()
        assert order["order_no"].startswith("WO-")
        assert order["status"] == "CONFIRMED"
        assert order["source"] == "AGENT"
        assert order["device_name"] == "SL8"
        assert order["suggested_owner"] == draft["suggested_owner"]
        assert order["created_by"] == "点检员"

        # 幂等：重复确认返回同一工单
        again = client.post(
            "/api/work-orders/confirm",
            json={"draft_id": draft_id, "confirmed_by": "班组长（网页端）", "role": "班组长"},
        )
        assert again.status_code == 200
        assert again.json()["order_no"] == order["order_no"]
        assert again.json()["id"] == order["id"]

        # 草稿状态已回写
        draft_after = client.get(f"/api/drafts/{draft_id}").json()
        assert draft_after["status"] == "CONFIRMED"
        assert draft_after["order_no"] == order["order_no"]

        # 工单可在列表与详情中查到
        orders = client.get("/api/work-orders?limit=200").json()
        assert any(o["order_no"] == order["order_no"] for o in orders)
        detail = client.get(f"/api/work-orders/{order['id']}")
        assert detail.status_code == 200
    finally:
        _cleanup(session_id, draft_id, client)


def test_fault_analysis_and_spare_and_clarify(client, session_id):
    try:
        r1 = client.post(
            "/api/chat",
            json={"message": "2026年10月到11月 各故障级别的故障次数和停机时长？", "session_id": session_id, "role": "点检员"},
        ).json()
        assert r1["intent"] == "fault_analysis"
        assert "119 次" in r1["answer"] and "114.84 小时" in r1["answer"]
        assert [s["tool"] for s in r1["steps"]] == ["statFault"]

        r2 = client.post(
            "/api/chat",
            json={"message": "限位开关备件价格是多少？", "session_id": session_id, "role": "点检员"},
        ).json()
        assert r2["intent"] == "spare_query"
        assert "3 种" in r2["answer"]
        assert r2["steps"][0]["tool"] == "querySpare" and r2["steps"][0]["ok"]
        assert r2["validation"]["passed"] is True

        r3 = client.post(
            "/api/chat",
            json={"message": "SL999 堵料开关缺失怎么办", "session_id": session_id, "role": "点检员"},
        ).json()
        assert r3["status"] == "clarify"
        assert "SL999" in r3["answer"] and "没有找到" in r3["answer"]
        assert r3["validation"]["passed"] is True
        assert r3["draft"] is None

        # 空消息与不存在的草稿
        assert client.post("/api/chat", json={"message": "   ", "session_id": session_id}).status_code == 422
        assert client.post(
            "/api/work-orders/confirm",
            json={"draft_id": "D_NOT_EXIST", "confirmed_by": "班组长", "role": "班组长"},
        ).status_code == 404
    finally:
        _cleanup(session_id, None, client)


def test_inspector_cannot_confirm_and_draft_not_persisted(client, session_id):
    data = client.post(
        "/api/chat",
        json={"message": "SL8 堵料开关缺失怎么办", "session_id": session_id, "role": "点检员"},
    ).json()
    draft_id = data["draft"]["draft_id"]
    try:
        resp = client.post(
            "/api/work-orders/confirm",
            json={"draft_id": draft_id, "confirmed_by": "点检员", "role": "点检员"},
        )
        assert resp.status_code == 403
        with SessionLocal() as db:
            rows = db.query(WorkOrder).filter(WorkOrder.session_id == session_id).all()
            assert rows == []
    finally:
        _cleanup(session_id, draft_id, client)