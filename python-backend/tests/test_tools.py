"""6 个业务工具的集成测试（直接落到真实 MySQL 数据）。"""
from app.agent.tools import ToolRegistry


def _call(retriever, db, name, args):
    return ToolRegistry(retriever).call(name, args, db)


def test_query_device(retriever, db):
    res = _call(retriever, db, "queryDevice", {"query": "SL8"})
    assert res.ok and res.data["found"]
    item = res.data["items"][0]
    assert item["name"] == "SL8"
    assert item["type_norm"] == "装船机"
    assert item["code"] == "HH00-SC00-ZC00-030-01"
    assert item["status_text"] == "在用"

    miss = _call(retriever, db, "queryDevice", {"query": "SL999"})
    assert miss.ok and miss.data["found"] is False


def test_find_similar_orders_precision(retriever, db):
    res = _call(
        retriever,
        db,
        "findSimilarOrders",
        {"device_name": "SL8", "fault_desc": "堵料开关", "top_k": 5},
    )
    assert res.ok
    data = res.data
    assert data["matched_count"] == 2
    assert data["corpus_hit_count"] == 25
    assert data["device_order_count"] == 138
    assert data["repair_level_mode"] == "Ⅲ"
    assert data["maintenance_level_mode"] == "Ⅱ"
    assert [x["start_time"] for x in data["items"]] == ["2026-10-27", "2026-10-01"]
    assert data["owner_ranking"][0]["name"]
    assert data["owner_ranking"][0]["emp_no"]
    # 不应把「SL8 回转锚固限位开关密封」误算进堵料工单
    assert all("堵料开关" in (x["content"] or "") + (x["project_name"] or "") for x in data["items"])


def test_draft_work_order_requires_real_device(retriever, db):
    bad = _call(
        retriever,
        db,
        "draftWorkOrder",
        {"device_name": "SL999", "content": "堵料开关缺失", "part_name": "尾部"},
    )
    assert bad.ok is False
    assert "不在设备台账" in (bad.error or "")

    good = _call(
        retriever,
        db,
        "draftWorkOrder",
        {
            "device_name": "SL8",
            "content": "SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？",
            "part_name": "接力尾车机构",
            "repair_level": "Ⅲ",
            "maintenance_level": "Ⅱ",
        },
    )
    assert good.ok
    draft = good.data["draft"]
    assert draft["suggested_owner"]
    assert draft["owner_no"]
    assert draft["repair_level"] == "Ⅲ" and draft["maintenance_level"] == "Ⅱ"
    assert draft["part_name"] == "接力尾车机构"


def test_stat_fault(retriever, db):
    res = _call(retriever, db, "statFault", {"start_month": "2026-10", "end_month": "2026-11"})
    assert res.ok
    data = res.data
    assert data["total_count"] == 119
    assert round(data["total_hours"], 2) == 114.84
    by_level = {x["level"]: x for x in data["by_level"]}
    assert by_level["Ⅰ"]["count"] == 8 and round(by_level["Ⅰ"]["hours"], 2) == 63.0
    assert by_level["Ⅱ"]["count"] == 22
    assert by_level["Ⅲ"]["count"] == 89 and round(by_level["Ⅲ"]["hours"], 2) == 21.88
    by_type = data["by_type"]
    assert by_type[0]["equipment_type"] == "翻车机" and by_type[0]["count"] == 80


def test_query_spare_exact_keyword(retriever, db):
    res = _call(retriever, db, "querySpare", {"keyword": "限位开关", "top_k": 5})
    assert res.ok
    data = res.data
    assert data["total_matched_materials"] == 3
    assert len(data["items"]) == 3
    assert all("限位开关" in it["material_name"] for it in data["items"])
    assert all(it["unit_norm"] for it in data["items"])
    assert data["items"][0]["material_code"] == "10131606"