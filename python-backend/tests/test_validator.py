"""结果校验器测试：设备位号幻觉、引用回溯、草稿字段校验。"""
from app.agent.validator import ResultValidator
from app.models import Staff


def test_find_unknown_device_codes(db):
    validator = ResultValidator(lambda: db)
    assert validator.find_unknown_device_codes("SL8 装船机在用，位号 HH00-SC00-ZC00-030-01") == []
    assert validator.find_unknown_device_codes("SL8 与 SL999 对比") == ["SL999"]
    assert validator.find_unknown_device_codes("没有位号") == []


def test_validate_citations(db):
    validator = ResultValidator(lambda: db)
    citations = [
        {"type": "device", "id": "SL8", "title": "SL8"},
        {"type": "standard", "id": 588, "title": "标准588"},
        {"type": "order", "id": "SL8@2026-10-01", "title": "历史工单"},
        {"type": "device", "id": "SL999", "title": "伪造设备"},
        {"type": "standard", "id": 999999, "title": "伪造标准"},
        {"type": "order", "id": "SL8@1999-01-01", "title": "伪造工单"},
    ]
    clean, issues = validator.validate_citations(citations)
    assert [c["id"] for c in clean] == ["SL8", 588, "SL8@2026-10-01"]
    assert len(issues) == 3
    assert all("引用校验失败" in i for i in issues)


def test_validate_draft(db):
    validator = ResultValidator(lambda: db)
    good = {
        "device_name": "SL8",
        "device_code": "HH00-SC00-ZC00-030-01",
        "part_name": "接力尾车机构",
        "project_name": "SL8 接力尾车尾部堵料开关缺失",
        "repair_level": "Ⅲ",
        "maintenance_level": "Ⅱ",
        "suggested_owner": db.query(Staff).first().name,
    }
    assert validator.validate_draft(good) == []

    bad = {
        "device_name": "SL999",
        "part_name": "",
        "project_name": "",
        "repair_level": "Ⅳ",
        "maintenance_level": "Ⅱ",
        "suggested_owner": "不存在的人",
    }
    issues = validator.validate_draft(bad)
    assert any("不在设备台账" in i for i in issues)
    assert any("起修等级非法" in i for i in issues)
    assert any("缺少部位名称" in i for i in issues)
    assert any("缺少检修项目名称" in i for i in issues)
    assert any("负责人" in i for i in issues)