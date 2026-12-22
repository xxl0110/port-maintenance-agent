"""6 个业务工具：参数 Schema、参数校验、数据库查询与归一化。

工具是 Agent 唯一的取数通道：模型只能调用注册表里的工具，返回的每个设备、标准、
工单、负责人均来自数据库，从源头切断幻觉。
"""
from __future__ import annotations

import logging
import re
from collections import Counter
from dataclasses import dataclass
from datetime import datetime
from typing import Any, Callable

from pydantic import BaseModel, Field, ValidationError
from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session

from app.models import CheckStandard, Equipment, FaultStat, MaintenanceOrder, SparePart, Staff
from app.normalize import EQUIPMENT_TYPES, LEVELS, normalize_level
from app.retrieval.hybrid import StandardRetriever
from app.retrieval.synonyms import SYNONYM_GROUPS, extract_terms

logger = logging.getLogger(__name__)

PRIORITY_TERMS: set[str] = {t for group in SYNONYM_GROUPS for t in group}
_MAIN_DEVICE_RE = re.compile(r"^(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH|DL)\d+(?:-\d+)?$")


# --------------------------------------------------------------------------- #
# 参数模型
# --------------------------------------------------------------------------- #
class QueryDeviceArgs(BaseModel):
    query: str = Field(description="设备位号（如 SL8）或设备名称/机种")


class SearchStandardArgs(BaseModel):
    keyword: str = Field(description="现场故障现象或检查关键词，如 堵料开关")
    equipment_type: str | None = Field(default=None, description="设备类型：装船机/翻车机/皮带机/取料机/堆料机/卸料小车")
    major: str | None = Field(default=None, description="检查专业：电气 或 机械")
    equipment_name: str | None = Field(default=None, description="设备位号，如 SL8，可选")
    top_k: int = Field(default=5, ge=1, le=10)


class FindSimilarOrdersArgs(BaseModel):
    device_name: str = Field(description="设备名称/位号，如 SL8")
    fault_desc: str = Field(default="", description="故障描述，如 堵料开关缺失")
    top_k: int = Field(default=5, ge=1, le=10)


class DraftWorkOrderArgs(BaseModel):
    device_name: str = Field(description="设备名称，如 SL8")
    part_name: str | None = Field(default=None, description="部位名称，如 接力尾车机构")
    project_name: str | None = Field(default=None, description="检修项目名称")
    content: str = Field(default="", description="问题描述/维修内容")
    repair_level: str | None = Field(default=None, description="起修等级：Ⅰ/Ⅱ/Ⅲ，不传则按历史工单众数")
    maintenance_level: str | None = Field(default=None, description="维修等级：Ⅰ/Ⅱ/Ⅲ，不传则按历史工单众数")
    suggested_owner: str | None = Field(default=None, description="建议负责人姓名，不传则按历史工单推荐")


class StatFaultArgs(BaseModel):
    start_month: str | None = Field(default=None, description="起始月份 YYYY-MM")
    end_month: str | None = Field(default=None, description="结束月份 YYYY-MM")
    equipment_type: str | None = Field(default=None, description="设备类型，可选")
    level: str | None = Field(default=None, description="故障级别：Ⅰ/Ⅱ/Ⅲ，可选")


class QuerySpareArgs(BaseModel):
    keyword: str = Field(description="物料名称关键词或物料编码")
    top_k: int = Field(default=5, ge=1, le=10)


# --------------------------------------------------------------------------- #
# 结果对象
# --------------------------------------------------------------------------- #
@dataclass
class ToolResult:
    ok: bool
    data: dict[str, Any]
    summary: str
    error: str | None = None


@dataclass
class ToolContext:
    db: Session
    retriever: StandardRetriever


ToolHandler = Callable[[Any, ToolContext], ToolResult]


# --------------------------------------------------------------------------- #
# 公共小工具
# --------------------------------------------------------------------------- #
def _f(value) -> float | None:
    return round(float(value), 4) if value is not None else None


def _equipment_item(e: Equipment) -> dict[str, Any]:
    return {
        "name": e.name,
        "code": e.code,
        "type_raw": e.type_raw,
        "type_norm": e.type_norm,
        "status": e.status,
        "status_text": "在用" if e.status == "1" else "停用",
        "manufacturer": e.manufacturer,
        "commissioned_date": e.commissioned_date,
        "is_main": bool(_MAIN_DEVICE_RE.match(e.name or "")),
    }


def _normalize_month(value: str | None) -> str | None:
    if not value:
        return None
    text = str(value).strip()
    m = re.match(r"^(\d{4})[-/.年]?(\d{1,2})月?$", text)
    if m:
        return f"{m.group(1)}-{int(m.group(2)):02d}"
    m = re.match(r"^(\d{1,2})月?$", text)
    if m:
        return f"2026-{int(m.group(1)):02d}"
    return text or None


def _normalize_major(major: str | None) -> str | None:
    if not major:
        return None
    if "电气" in major or major.upper() == "E":
        return "电气"
    if "机械" in major:
        return "机械"
    return major


# --------------------------------------------------------------------------- #
# 工具实现
# --------------------------------------------------------------------------- #
def _tool_query_device(args: QueryDeviceArgs, ctx: ToolContext) -> ToolResult:
    db = ctx.db
    q = args.query.strip()
    items: list[Equipment] = []
    match_mode = "none"

    exact_name = list(db.scalars(select(Equipment).where(func.lower(Equipment.name) == q.lower())).all())
    if exact_name:
        items, match_mode = exact_name, "exact_name"
    else:
        exact_code = list(db.scalars(select(Equipment).where(func.lower(Equipment.code) == q.lower())).all())
        if exact_code:
            items, match_mode = exact_code, "exact_code"
    if not items:
        like = f"%{q}%"
        items = list(
            db.scalars(
                select(Equipment)
                .where(or_(Equipment.name.like(like), Equipment.code.like(like)))
                .limit(12)
            ).all()
        )
        match_mode = "fuzzy" if items else "none"
    if not items and q in EQUIPMENT_TYPES:
        items = list(db.scalars(select(Equipment).where(Equipment.type_norm == q).limit(12)).all())
        match_mode = "type" if items else "none"

    found = bool(items)
    ambiguous = found and len(items) > 1 and match_mode in ("exact_name", "fuzzy")
    data = {
        "query": q,
        "found": found,
        "count": len(items),
        "ambiguous": ambiguous,
        "match_mode": match_mode,
        "items": [_equipment_item(e) for e in items[:8]],
    }
    if not found:
        summary = f"未找到设备「{q}」"
    elif len(items) == 1:
        e = items[0]
        summary = f"命中设备 {e.name}（{e.type_norm}，位号 {e.code}，{'在用' if e.status == '1' else '停用'}）"
    else:
        names = "、".join(e.name for e in items[:5])
        summary = f"匹配到 {len(items)} 条设备记录：{names}"
    return ToolResult(ok=True, data=data, summary=summary)


def _tool_search_standard(args: SearchStandardArgs, ctx: ToolContext) -> ToolResult:
    result = ctx.retriever.search(
        keyword=args.keyword,
        equipment_type=args.equipment_type,
        major=_normalize_major(args.major),
        equipment_name=args.equipment_name,
        top_k=min(max(args.top_k, 1), 10),
    )
    items = result.get("items", [])
    if items:
        top = items[0]
        summary = (
            f"检索「{args.keyword}」：直接命中 {result['keyword_direct_hits']} 条，"
            f"扩展命中 {result['keyword_expanded_hits']} 条，语义召回 {result['semantic_hits']} 条；"
            f"Top1=第{top['seq']}条 {top['inspect_part']}（{top['equipment_type']}/{top['inspect_major']}）"
        )
    else:
        summary = f"检索「{args.keyword}」未命中任何标准"
    return ToolResult(ok=True, data=result, summary=summary)


def _similar_orders_data(db: Session, device_name: str, fault_desc: str, top_k: int) -> dict[str, Any]:
    terms = extract_terms(fault_desc) if fault_desc else []
    core_terms = [t for t in terms if t in PRIORITY_TERMS]
    corpus_keyword = core_terms[0] if core_terms else (terms[0] if terms else "")

    # 全库命中数（用于回答"全库含堵料 25 条"）
    corpus_hits = 0
    if corpus_keyword:
        like = f"%{corpus_keyword}%"
        corpus_hits = int(
            db.scalar(
                select(func.count())
                .select_from(MaintenanceOrder)
                .where(
                    or_(
                        MaintenanceOrder.content.like(like),
                        MaintenanceOrder.project_name.like(like),
                        MaintenanceOrder.part_name.like(like),
                    )
                )
            )
            or 0
        )

    device_orders = list(
        db.scalars(select(MaintenanceOrder).where(MaintenanceOrder.device_name == device_name)).all()
    )
    device_owners = Counter(o.owner_name for o in device_orders if o.owner_name)

    # 主短语：故障描述里命中的最长领域词（如「堵料开关」），优先用它筛历史工单，
    # 避免同义组里的泛词（如「限位开关」）把不相关工单带进来
    group_terms = [t for g in SYNONYM_GROUPS for t in g]
    phrase_hits = sorted({t for t in group_terms if t and t in (fault_desc or "")}, key=len, reverse=True)
    primary_phrase = phrase_hits[0] if phrase_hits else ""

    def _haystack(o: MaintenanceOrder) -> str:
        return " ".join(filter(None, [o.content, o.project_name, o.part_name]))

    qualified: list[MaintenanceOrder]
    if primary_phrase:
        qualified = [o for o in device_orders if primary_phrase in _haystack(o)]
        if not qualified and len(primary_phrase) >= 3:
            # 主短语没有命中时退一步，用同义核心词
            fallback_terms = [t for t in core_terms if len(t) >= 2][:6]
            qualified = [o for o in device_orders if any(t in _haystack(o) for t in fallback_terms)]
    elif terms:
        strict_terms = [t for t in terms if (t in PRIORITY_TERMS and len(t) >= 3) or len(t) >= 4][:6]
        qualified = [o for o in device_orders if any(t in _haystack(o) for t in (strict_terms or terms[:4]))]
    else:
        qualified = []

    scored: list[tuple[float, MaintenanceOrder, list[str]]] = []
    for o in qualified:
        hay = _haystack(o)
        score = 0.0
        matched: list[str] = []
        for t in terms:
            if t and t in hay:
                score += 3.0 if t in PRIORITY_TERMS else 1.0
                matched.append(t)
        if primary_phrase and primary_phrase in hay:
            score += 6.0
        if fault_desc and fault_desc in hay:
            score += 5.0
        scored.append((score, o, matched))

    scored.sort(key=lambda x: (-x[0], -(x[1].start_time.timestamp() if x[1].start_time else 0.0)))
    matched_orders = [o for _, o, _ in scored]

    base = matched_orders[:20] or device_orders
    repair_mode = Counter(o.repair_level for o in base if o.repair_level).most_common(1)
    maint_mode = Counter(o.maintenance_level for o in base if o.maintenance_level).most_common(1)

    matched_owner_counts = Counter(o.owner_name for o in matched_orders if o.owner_name)
    owner_ranking: list[dict[str, Any]] = []
    for name, cnt in sorted(
        matched_owner_counts.items(), key=lambda kv: (-kv[1], -device_owners.get(kv[0], 0))
    ):
        emp_no = next((o.owner_no for o in matched_orders if o.owner_name == name and o.owner_no), None)
        owner_ranking.append(
            {
                "name": name,
                "emp_no": emp_no,
                "matched_count": cnt,
                "device_order_count": device_owners.get(name, 0),
            }
        )
    if not owner_ranking:
        for name, cnt in device_owners.most_common(3):
            emp_no = next((o.owner_no for o in device_orders if o.owner_name == name and o.owner_no), None)
            owner_ranking.append(
                {"name": name, "emp_no": emp_no, "matched_count": 0, "device_order_count": cnt}
            )

    items = []
    for score, o, matched in scored[: max(1, top_k)]:
        items.append(
            {
                "start_time": o.start_time.strftime("%Y-%m-%d") if o.start_time else None,
                "device_name": o.device_name,
                "project_name": o.project_name,
                "part_name": o.part_name,
                "owner_name": o.owner_name,
                "owner_no": o.owner_no,
                "repair_level": o.repair_level,
                "maintenance_level": o.maintenance_level,
                "major": o.major,
                "flow": o.flow,
                "content": o.content,
                "score": round(score, 2),
                "matched_terms": matched[:6],
            }
        )

    return {
        "device_name": device_name,
        "fault_desc": fault_desc,
        "primary_phrase": primary_phrase,
        "corpus_keyword": corpus_keyword,
        "corpus_hit_count": corpus_hits,
        "device_order_count": len(device_orders),
        "matched_count": len(scored),
        "repair_level_mode": repair_mode[0][0] if repair_mode else None,
        "maintenance_level_mode": maint_mode[0][0] if maint_mode else None,
        "owner_ranking": owner_ranking[:5],
        "items": items,
    }


def _tool_find_similar_orders(args: FindSimilarOrdersArgs, ctx: ToolContext) -> ToolResult:
    data = _similar_orders_data(ctx.db, args.device_name.strip(), args.fault_desc.strip(), args.top_k)
    if data["items"]:
        first = data["items"][0]
        summary = (
            f"{args.device_name} 历史工单 {data['device_order_count']} 条，相关命中 {data['matched_count']} 条；"
            f"全库含「{data['corpus_keyword']}」{data['corpus_hit_count']} 条；Top1 为 {first['start_time']} {first['project_name']}"
        )
    else:
        summary = f"{args.device_name} 无相关历史工单（设备工单总数 {data['device_order_count']}）"
    return ToolResult(ok=True, data=data, summary=summary)


def _tool_draft_work_order(args: DraftWorkOrderArgs, ctx: ToolContext) -> ToolResult:
    db = ctx.db
    device = db.scalar(select(Equipment).where(Equipment.name == args.device_name.strip()).limit(1))
    if device is None:
        return ToolResult(
            ok=False,
            data={},
            summary="设备校验失败",
            error=f"设备「{args.device_name}」不在设备台账中，不能生成工单草稿",
        )
    if device.status != "1":
        # 停用设备仍可生成草稿，但要在依据里标明
        status_note = "停用"
    else:
        status_note = "在用"

    sim = _similar_orders_data(db, device.name, args.content or args.project_name or "", 5)
    candidates = sim["owner_ranking"]
    owner_name: str | None = None
    owner_no: str | None = None

    if args.suggested_owner:
        staff = db.scalar(select(Staff).where(Staff.name == args.suggested_owner.strip()).limit(1))
        history_no = next(
            (o.owner_no for o in db.scalars(select(MaintenanceOrder).where(MaintenanceOrder.owner_name == args.suggested_owner.strip()).limit(20)).all() if o.owner_no),
            None,
        )
        if staff is None and history_no is None:
            return ToolResult(
                ok=False,
                data={},
                summary="负责人校验失败",
                error=f"负责人「{args.suggested_owner}」不存在于人员库或历史工单中",
            )
        owner_name = args.suggested_owner.strip()
        owner_no = history_no or (staff.user_id if staff else None)
    elif candidates:
        owner_name = candidates[0]["name"]
        owner_no = candidates[0].get("emp_no")
        # 负责人必须能在人员库或历史工单中核实
        staff = db.scalar(select(Staff).where(Staff.name == owner_name).limit(1))
        if staff is None:
            owner_name, owner_no = None, None

    repair_level = normalize_level(args.repair_level) or sim["repair_level_mode"] or "Ⅲ"
    maintenance_level = normalize_level(args.maintenance_level) or sim["maintenance_level_mode"] or "Ⅱ"
    if repair_level not in LEVELS or maintenance_level not in LEVELS:
        return ToolResult(
            ok=False,
            data={},
            summary="等级校验失败",
            error=f"起修等级/维修等级必须为 Ⅰ、Ⅱ、Ⅲ 之一，收到：{args.repair_level}/{args.maintenance_level}",
        )

    first_item = sim["items"][0] if sim["items"] else {}
    part_name = args.part_name or first_item.get("part_name") or "待现场确认部位"
    project_name = (
        args.project_name
        or first_item.get("project_name")
        or f"{device.name} {args.content[:40] if args.content else '检修'}"
    )
    content = args.content or project_name

    draft = {
        "device_name": device.name,
        "device_code": device.code,
        "device_type": device.type_norm,
        "device_status": status_note,
        "part_name": part_name,
        "project_name": project_name[:255],
        "content": content[:1000],
        "repair_level": repair_level,
        "maintenance_level": maintenance_level,
        "suggested_owner": owner_name,
        "owner_no": owner_no,
        "owner_candidates": candidates[:3],
        "levels_basis": {
            "repair": "调用方指定" if args.repair_level else f"匹配工单众数（{sim['matched_count']} 条）",
            "maintenance": "调用方指定" if args.maintenance_level else f"匹配工单众数（{sim['matched_count']} 条）",
            "owner": "调用方指定" if args.suggested_owner else "匹配工单负责人频次 + 设备历史工单量",
        },
    }
    return ToolResult(
        ok=True,
        data={"draft": draft, "basis": {"similar_count": sim["matched_count"], "corpus_keyword": sim["corpus_keyword"]}},
        summary=(
            f"生成工单草稿：{device.name} / {part_name} / 起修{repair_level} / 维修{maintenance_level} / "
            f"建议负责人 {owner_name or '待定'}"
        ),
    )


def _tool_stat_fault(args: StatFaultArgs, ctx: ToolContext) -> ToolResult:
    db = ctx.db
    start_month = _normalize_month(args.start_month)
    end_month = _normalize_month(args.end_month)
    level = normalize_level(args.level) if args.level else None

    rows = list(db.scalars(select(FaultStat)).all())
    filtered = []
    for r in rows:
        if start_month and (r.month or "") < start_month:
            continue
        if end_month and (r.month or "") > end_month:
            continue
        if args.equipment_type and r.equipment_type != args.equipment_type:
            continue
        if level and normalize_level(r.fault_level) != level:
            continue
        filtered.append(r)

    total_count = sum(r.fault_count or 0 for r in filtered)
    total_hours = round(sum(float(r.fault_hours or 0) for r in filtered), 2)

    by_level: dict[str, dict[str, Any]] = {}
    for lv in LEVELS:
        lv_rows = [r for r in filtered if normalize_level(r.fault_level) == lv]
        cnt = sum(r.fault_count or 0 for r in lv_rows)
        hrs = round(sum(float(r.fault_hours or 0) for r in lv_rows), 2)
        by_level[lv] = {
            "level": lv,
            "count": cnt,
            "hours": hrs,
            "avg_hours": round(hrs / cnt, 2) if cnt else 0.0,
            "count_share": round(cnt / total_count * 100, 1) if total_count else 0.0,
            "hours_share": round(hrs / total_hours * 100, 1) if total_hours else 0.0,
        }

    by_type: dict[str, dict[str, Any]] = {}
    for r in filtered:
        key = r.equipment_type or "未知"
        entry = by_type.setdefault(key, {"equipment_type": key, "count": 0, "hours": 0.0})
        entry["count"] += r.fault_count or 0
        entry["hours"] = round(entry["hours"] + float(r.fault_hours or 0), 2)
    type_list = sorted(by_type.values(), key=lambda x: (-x["count"], -x["hours"]))

    months = sorted({r.month for r in filtered if r.month})
    data = {
        "filters": {
            "start_month": start_month,
            "end_month": end_month,
            "equipment_type": args.equipment_type,
            "level": level,
        },
        "months": months,
        "row_count": len(filtered),
        "total_count": total_count,
        "total_hours": total_hours,
        "by_level": [by_level[lv] for lv in LEVELS if by_level[lv]["count"] > 0],
        "by_type": type_list[:8],
    }
    scope = f"{start_month or '最早'}至{end_month or '最新'}"
    if args.equipment_type:
        scope += f"·{args.equipment_type}"
    if level:
        scope += f"·{level}级"
    summary = f"故障统计（{scope}）：共 {total_count} 次、{total_hours} 小时，{len(filtered)} 条统计行"
    return ToolResult(ok=True, data=data, summary=summary)


def _tool_query_spare(args: QuerySpareArgs, ctx: ToolContext) -> ToolResult:
    db = ctx.db
    keyword = args.keyword.strip()
    terms = extract_terms(keyword)
    if not terms:
        terms = [keyword]
    terms = terms[:14]

    rows = list(db.scalars(select(SparePart)).all())
    # 按物料编码取最近一次业务记录作为代表
    latest: dict[str, SparePart] = {}
    for r in rows:
        if not r.material_code:
            continue
        cur = latest.get(r.material_code)
        if cur is None or (r.biz_time or datetime.min) > (cur.biz_time or datetime.min):
            latest[r.material_code] = r

    # 关键词本身能直接命中物料名时，只用关键词；否则才放宽到同义/切词
    exact_rows = [
        r for r in latest.values() if keyword == r.material_code or keyword in (r.material_name or "")
    ]
    pool = exact_rows if exact_rows else list(latest.values())

    matched_items = []
    for r in pool:
        name = r.material_name or ""
        if keyword != r.material_code and keyword not in name and not any(t in name for t in terms):
            continue
        matched_terms = [t for t in terms if t in name]
        score = sum(3.0 if t in PRIORITY_TERMS else 1.0 for t in matched_terms)
        if keyword and keyword in name:
            score += 5.0
        if keyword == r.material_code:
            score += 10.0
        if score <= 0:
            continue
        matched_items.append((score, r, matched_terms))

    matched_items.sort(key=lambda x: (-x[0], x[1].material_code))
    top = matched_items[: max(1, args.top_k)]
    items = []
    for score, r, matched_terms in top:
        items.append(
            {
                "material_code": r.material_code,
                "material_name": r.material_name,
                "unit_raw": r.unit_raw,
                "unit_norm": r.unit_norm,
                "internal_price": _f(r.internal_price),
                "outbound_qty": _f(r.outbound_qty),
                "latest_time": r.biz_time.strftime("%Y-%m-%d %H:%M") if r.biz_time else None,
                "category_name": r.category_name,
                "matched_terms": matched_terms[:5],
            }
        )
    data = {
        "keyword": keyword,
        "total_matched_materials": len(matched_items),
        "items": items,
        "unit_note": "计量单位已按标准归一（EA/PC/个/只→件，KG/千克→千克，TO/吨→吨，L/升→升，M/米→米），价格为单位内部附加价",
    }
    if items:
        first = items[0]
        summary = (
            f"备件检索「{keyword}」命中 {len(matched_items)} 种物料，Top1={first['material_code']} "
            f"{first['material_name'][:24]}（{first['internal_price']} 元/{first['unit_norm']}）"
        )
    else:
        summary = f"备件库未检索到「{keyword}」相关物料"
    return ToolResult(ok=True, data=data, summary=summary)


# --------------------------------------------------------------------------- #
# 工具注册表
# --------------------------------------------------------------------------- #
@dataclass
class ToolSpec:
    name: str
    description: str
    args_model: type[BaseModel]
    handler: ToolHandler


class ToolRegistry:
    def __init__(self, retriever: StandardRetriever):
        self.retriever = retriever
        self._specs: dict[str, ToolSpec] = {
            "queryDevice": ToolSpec(
                name="queryDevice",
                description="按设备位号或名称查询设备台账，返回设备位号、归一机种、在用状态、厂家、投用日期。回答任何设备问题前必须先调用。",
                args_model=QueryDeviceArgs,
                handler=_tool_query_device,
            ),
            "searchStandard": ToolSpec(
                name="searchStandard",
                description="检索设备检查项目标准库（611 条），混合关键词与语义召回。入参 keyword 必填，equipment_type/major 可选。",
                args_model=SearchStandardArgs,
                handler=_tool_search_standard,
            ),
            "findSimilarOrders": ToolSpec(
                name="findSimilarOrders",
                description="检索某设备的历史维修工单（2026-10 至 2026-11），返回相似工单、负责人、部位、等级统计与建议负责人排名。",
                args_model=FindSimilarOrdersArgs,
                handler=_tool_find_similar_orders,
            ),
            "draftWorkOrder": ToolSpec(
                name="draftWorkOrder",
                description="生成检修工单草稿（不直接落库，需班组长确认）。设备、负责人、等级都会做入库校验，不传等级/负责人时按历史工单众数推荐。",
                args_model=DraftWorkOrderArgs,
                handler=_tool_draft_work_order,
            ),
            "statFault": ToolSpec(
                name="statFault",
                description="按月份范围、设备类型、故障级别统计故障次数与停机时长（小时），并给出分级占比。",
                args_model=StatFaultArgs,
                handler=_tool_stat_fault,
            ),
            "querySpare": ToolSpec(
                name="querySpare",
                description="查询备件物料的编码、名称、归一单位与内部附加价，支持物料名称关键词或编码。",
                args_model=QuerySpareArgs,
                handler=_tool_query_spare,
            ),
        }

    @property
    def names(self) -> list[str]:
        return list(self._specs)

    def schemas(self) -> list[dict[str, Any]]:
        """OpenAI Function Calling 工具描述。"""
        result = []
        for spec in self._specs.values():
            result.append(
                {
                    "type": "function",
                    "function": {
                        "name": spec.name,
                        "description": spec.description,
                        "parameters": spec.args_model.model_json_schema(),
                    },
                }
            )
        return result

    def call(self, name: str, args: dict[str, Any], db: Session) -> ToolResult:
        spec = self._specs.get(name)
        if spec is None:
            return ToolResult(ok=False, data={}, summary="未知工具", error=f"工具「{name}」未注册")
        try:
            parsed = spec.args_model.model_validate(args or {})
        except ValidationError as exc:
            errors = "; ".join(f"{'.'.join(str(p) for p in e['loc'])}: {e['msg']}" for e in exc.errors()[:3])
            return ToolResult(ok=False, data={}, summary="参数校验失败", error=f"参数校验失败：{errors}")
        try:
            return spec.handler(parsed, ToolContext(db=db, retriever=self.retriever))
        except Exception as exc:  # noqa: BLE001
            logger.exception("工具 %s 执行异常", name)
            return ToolResult(ok=False, data={}, summary="工具执行异常", error=f"工具执行异常：{type(exc).__name__}: {exc}")