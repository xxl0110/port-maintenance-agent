"""数据归一化单元测试：单位、等级、负责人、机种、脱敏。"""
from app.normalize import (
    clean_text,
    mask_phone,
    normalize_equipment_type,
    normalize_level,
    normalize_unit,
    parse_owner,
)


def test_normalize_unit():
    assert normalize_unit("EA") == "件"
    assert normalize_unit("PC") == "件"
    assert normalize_unit("pc") == "件"
    assert normalize_unit("个") == "件"
    assert normalize_unit("只") == "件"
    assert normalize_unit("KG") == "千克"
    assert normalize_unit("TO") == "吨"
    assert normalize_unit("L") == "升"
    assert normalize_unit("M") == "米"
    assert normalize_unit(" 台 ") == "台"
    assert normalize_unit("自定义单位") == "自定义单位"
    assert normalize_unit(None) is None


def test_normalize_level():
    assert normalize_level("Ⅲ级") == "Ⅲ"
    assert normalize_level("Ⅱ级") == "Ⅱ"
    assert normalize_level("I级") == "Ⅰ"
    assert normalize_level("II") == "Ⅱ"
    assert normalize_level("III") == "Ⅲ"
    assert normalize_level("1") == "Ⅰ"
    assert normalize_level("二级") == "Ⅱ"
    assert normalize_level("三级") == "Ⅲ"
    assert normalize_level("未知") is None
    assert normalize_level("") is None


def test_parse_owner_and_mask_phone():
    assert parse_owner("张三(20000001)") == ("张三", "20000001")
    assert parse_owner("李四（20000002）") == ("李四", "20000002")
    assert parse_owner("张三") == ("张三", None)
    assert parse_owner(None) == (None, None)
    assert mask_phone("13812345678") == "138****5678"
    assert mask_phone("12345") == "12345"
    assert mask_phone(None) is None


def test_normalize_equipment_type():
    assert normalize_equipment_type("HH00-SC00-CD00-010-01", "10T") == "翻车机"
    assert normalize_equipment_type("HH00-SC00-ZC00-030-01", "8000T/H") == "装船机"
    assert normalize_equipment_type("HH00-SC00-QL00-001-01", "3000T/H") == "取料机"
    assert normalize_equipment_type("HH00-SC00-DL00-001-01", "3000T/H") == "堆料机"
    assert normalize_equipment_type("HH00-SC00-PDJ0-001-01", "1400mm") == "皮带机"
    assert normalize_equipment_type("HH00-SC00-XL00-001-01", "500T/H") == "卸料小车"
    assert normalize_equipment_type(None, "皮带机") == "皮带机"
    assert normalize_equipment_type("UNKNOWN", None) == "其他"


def test_clean_text():
    assert clean_text("\u3000 测试 \u3000") == "测试"
    assert clean_text("") is None
    assert clean_text(None) is None