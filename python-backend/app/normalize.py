"""数据归一化：设备机种、计量单位、负责人、日期与脱敏。

源数据里的脏点集中在这里处理，工具层和模型只面对干净结构。
"""
from __future__ import annotations

import re
from datetime import date, datetime
from decimal import Decimal, InvalidOperation
from typing import Any

# 设备位号第二段编码 → 机种（台账里的「设备类型」混着 8000T/H 等规格，不可直接当类型用）
SEGMENT_TO_TYPE: dict[str, str] = {
    "CD00": "翻车机",
    "ZC00": "装船机",
    "QL00": "取料机",
    "DL00": "堆料机",
    "PDJ0": "皮带机",
    "XL00": "卸料小车",
}

EQUIPMENT_TYPES: list[str] = ["装船机", "翻车机", "皮带机", "取料机", "堆料机", "卸料小车"]
LEVELS: list[str] = ["Ⅰ", "Ⅱ", "Ⅲ"]

# 备件库 8 类混用单位归一到标准写法
UNIT_NORMALIZE: dict[str, str] = {
    "个": "件", "件": "件", "EA": "件", "PC": "件", "只": "件",
    "台": "台", "套": "套", "根": "根", "卷": "卷", "米": "米", "M": "米",
    "条": "条", "把": "把", "片": "片", "块": "块", "瓶": "瓶", "盒": "盒",
    "盘": "盘", "支": "支", "罐": "罐", "组": "组", "袋": "袋", "副": "副",
    "桶": "桶", "张": "张", "架": "架", "吨": "吨", "TO": "吨",
    "KG": "千克", "千克": "千克", "升": "升", "L": "升", "毫升": "毫升",
    "平方米": "平方米",
}

_OWNER_RE = re.compile(r"^\s*(.*?)\s*[（(]\s*(\d+)\s*[)）]\s*$")
_SEGMENT_RE = re.compile(r"^HH00-SC00-([A-Z0-9]+)-")


def clean_text(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).replace("\u3000", " ").strip()
    return text or None


def normalize_equipment_type(code: str | None, raw_type: str | None) -> str:
    """根据位号编码归一机种；取不到时退回原始类型。"""
    if code:
        m = _SEGMENT_RE.match(code.strip())
        if m and m.group(1) in SEGMENT_TO_TYPE:
            return SEGMENT_TO_TYPE[m.group(1)]
    raw = (raw_type or "").strip()
    for t in EQUIPMENT_TYPES:
        if t in raw:
            return t
    return "其他"


def normalize_unit(unit: str | None) -> str | None:
    if not unit:
        return None
    u = unit.strip()
    return UNIT_NORMALIZE.get(u, UNIT_NORMALIZE.get(u.upper(), u))


def parse_owner(raw: Any) -> tuple[str | None, str | None]:
    """'张三(20000001)' → ('张三', '20000001')。"""
    text = clean_text(raw)
    if not text:
        return None, None
    m = _OWNER_RE.match(text)
    if not m:
        return text, None
    return (clean_text(m.group(1)), m.group(2))


def parse_datetime_loose(value: Any) -> datetime | None:
    if value is None or value == "":
        return None
    if isinstance(value, datetime):
        return value
    if isinstance(value, date):
        return datetime(value.year, value.month, value.day)
    text = str(value).strip()
    if not text or "数据行数" in text:
        return None
    for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M", "%Y-%m-%d"):
        try:
            return datetime.strptime(text[:19], fmt)
        except ValueError:
            continue
    return None


def parse_date_str(value: Any) -> str | None:
    if value is None or value == "":
        return None
    if isinstance(value, (datetime, date)):
        return value.strftime("%Y-%m-%d")
    dt = parse_datetime_loose(value)
    return dt.strftime("%Y-%m-%d") if dt else clean_text(value)


def to_decimal(value: Any) -> Decimal | None:
    if value is None or value == "":
        return None
    try:
        return Decimal(str(value).strip())
    except (InvalidOperation, ValueError):
        return None


def to_int(value: Any) -> int | None:
    if value is None or value == "":
        return None
    try:
        return int(float(str(value).strip()))
    except (TypeError, ValueError):
        return None


def mask_phone(phone: str | None) -> str | None:
    """接口返回时对手机号脱敏：138****1234。"""
    if not phone:
        return None
    digits = phone.strip()
    if len(digits) >= 7:
        return f"{digits[:3]}****{digits[-4:]}"
    return digits


def normalize_level(value: Any) -> str | None:
    """把 I/II/III、Ⅰ级、二级等写法归一为罗马数字 Ⅰ/Ⅱ/Ⅲ。"""
    text = clean_text(value)
    if not text:
        return None
    mapping = {
        "I": "Ⅰ", "II": "Ⅱ", "III": "Ⅲ", "1": "Ⅰ", "2": "Ⅱ", "3": "Ⅲ",
        "一级": "Ⅰ", "二级": "Ⅱ", "三级": "Ⅲ",
        "Ⅰ级": "Ⅰ", "Ⅱ级": "Ⅱ", "Ⅲ级": "Ⅲ",
    }
    t = text.upper().replace("Ⅰ", "I").replace("Ⅱ", "II").replace("Ⅲ", "III")
    for key in ("III", "II", "I"):
        if key in t:
            return {"I": "Ⅰ", "II": "Ⅱ", "III": "Ⅲ"}[key]
    for key, val in mapping.items():
        if text == key:
            return val
    return None