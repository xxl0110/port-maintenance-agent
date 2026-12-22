"""本地规则规划器（降级模式）。

模型不可用时，用「意图路由 + 关键词抽取 + 固定工具链 + 模板拼装」跑通同样的业务闭环：
- 工单链路固定四步：queryDevice → searchStandard → findSimilarOrders → draftWorkOrder
- 所有数字和结论来自工具返回的真实数据，模板只负责组织语言
"""
from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

from app.agent.tools import ToolResult
from app.normalize import EQUIPMENT_TYPES, normalize_level
from app.retrieval.synonyms import SYNONYM_GROUPS, extract_device_codes

_MAIN_DEVICE_RE = re.compile(r"^(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH|DL)\d+(?:-\d+)?$")

_ACTION_WORDS = (
    "堵", "缺失", "损坏", "漏油", "漏", "异响", "故障", "更换", "改造", "报警", "失灵",
    "开裂", "过热", "跑偏", "停机", "处理", "检修", "工单", "维修", "怎么办", "修",
)
_STANDARD_WORDS = ("标准", "规程", "检查项目", "检查周期", "检查标准", "检查要求", "怎么检查", "如何检查")
_DEVICE_WORDS = ("台账", "设备信息", "设备状态", "是什么设备", "什么设备", "查设备", "投用日期", "生产厂家", "哪个部门")
_ELECTRIC_WORDS = ("电气", "开关", "变频", "电缆", "电机", "接线", "保护", "报警", "漏电", "配电", "端子", "限位")
_MECHANICAL_WORDS = ("机械", "润滑", "油脂", "轴承", "滚筒", "托辊", "减速机", "制动", "液压", "漏油", "异响", "振动", "焊缝", "螺栓")

RUN_TOOL = Callable[[str, dict[str, Any]], ToolResult]


@dataclass
class PlanResult:
    intent: str
    answer: str
    status: str = "ok"
    draft: dict[str, Any] | None = None
    extra: dict[str, Any] = field(default_factory=dict)


def _flat(text: str | None, limit: int = 300) -> str:
    s = re.sub(r"\s+", " ", text or "").strip()
    return s if len(s) <= limit else s[:limit] + "…"


class RulePlanner:
    def __init__(self, run_tool: RUN_TOOL, session_factory: Callable):
        self.run_tool = run_tool
        self.session_factory = session_factory

    # ------------------------------------------------------------------ #
    # 入口
    # ------------------------------------------------------------------ #
    def run(self, message: str, device_hint: str | None = None) -> PlanResult:
        message = (message or "").strip()
        device = self._resolve_device(message, device_hint)
        intent = self._classify(message, device)

        if intent == "spare_query":
            return self._handle_spare(message)
        if intent == "fault_analysis":
            return self._handle_stat(message)
        if intent == "standard_search":
            return self._handle_standard(message, device)
        if intent == "device_query":
            return self._handle_device(message, device)
        if intent == "work_order_draft":
            return self._handle_work_order(message, device)
        return self._clarify()

    # ------------------------------------------------------------------ #
    # 意图与实体抽取
    # ------------------------------------------------------------------ #
    def _resolve_device(self, message: str, hint: str | None) -> str | None:
        if hint and hint.strip():
            return hint.strip()
        codes = extract_device_codes(message)
        if codes:
            return codes[0]
        # 用台账里的主机型名称做最长匹配（避免把「电动机」等部件名当设备）
        upper = message.upper()
        with self.session_factory() as db:
            from sqlalchemy import select

            from app.models import Equipment

            names = [n for n in db.scalars(select(Equipment.name).distinct()).all() if n]
        main_names = sorted((n for n in names if _MAIN_DEVICE_RE.match(n)), key=len, reverse=True)
        for name in main_names:
            if name.upper() in upper:
                return name
        return None

    def _classify(self, message: str, device: str | None) -> str:
        if any(k in message for k in ("备件", "物料", "库存", "多少钱", "价格", "单价", "领用")):
            return "spare_query"
        if any(k in message for k in ("故障统计", "故障数", "故障次数", "停机时长", "故障时长", "统计", "故障分布", "故障级别", "各故障")):
            return "fault_analysis"
        has_action = any(w in message for w in _ACTION_WORDS)
        has_standard = any(w in message for w in _STANDARD_WORDS)
        has_device_word = any(w in message for w in _DEVICE_WORDS)
        # 「要停机处理吗」「怎么处理」属于检修决策，走工单链路而不是标准检索
        decision = any(w in message for w in ("要停机", "怎么处理", "怎么办", "需要处理", "检修", "维修", "工单"))
        if device and has_action and (decision or not has_standard):
            return "work_order_draft"
        if has_standard:
            return "standard_search"
        if device and has_device_word:
            return "device_query"
        if device and has_action:
            return "work_order_draft"
        if device:
            return "device_query"
        if any(t in message for t in EQUIPMENT_TYPES) and has_standard:
            return "standard_search"
        return "clarify"

    def _extract_keyword(self, message: str, device_name: str | None) -> str:
        text = message
        if device_name:
            text = re.sub(re.escape(device_name), " ", text, flags=re.IGNORECASE)
        all_terms = [t for g in SYNONYM_GROUPS for t in g]
        hits = sorted((t for t in all_terms if t in text), key=len, reverse=True)
        if hits:
            return hits[0]
        cleaned = re.sub(
            r"(请问|帮我|查一下|查询|看一下|检查标准|检查项目|检查周期|检查要求|有哪些|是什么|怎么|如何|"
            r"电气|机械|标准|规程|要求|的|吗|呢|？|\?|，|,|。|、|\s)+",
            " ",
            text,
        ).strip()
        cleaned = re.sub(r"\s+", " ", cleaned)
        return cleaned[:24] if cleaned else message[:24]

    def _detect_major(self, message: str) -> str | None:
        if any(w in message for w in _ELECTRIC_WORDS):
            return "电气"
        if any(w in message for w in _MECHANICAL_WORDS):
            return "机械"
        return None

    # ------------------------------------------------------------------ #
    # 备件查询
    # ------------------------------------------------------------------ #
    def _handle_spare(self, message: str) -> PlanResult:
        keyword = re.sub(
            r"(请问|帮我|查一下|查询|看看|备件|物料|库存|多少钱|价格|单价|是多少|多少|领用|采购|有没有|有哪些|情况|信息|的|吗|呢|？|\?|，|,|。|\s)+",
            " ",
            message,
        ).strip()
        keyword = re.sub(r"\s+", " ", keyword).strip(" 是") or message.strip()
        result = self.run_tool("querySpare", {"keyword": keyword, "top_k": 5})
        if not result.ok:
            return PlanResult("spare_query", f"备件查询失败：{result.error}", status="error")
        data = result.data
        items = data.get("items", [])
        if not items:
            return PlanResult(
                "spare_query",
                f"【结论】备件库中未找到与「{keyword}」匹配的物料。\n"
                "【建议】可改用物料编码（8 位数字）或更短的关键词（如「限位开关」「轴承」）重试。",
            )
        lines = [f"【结论】备件库中与「{keyword}」相关的物料共 {data['total_matched_materials']} 种，按物料编码去重后列出前 {len(items)} 种。", "【备件明细】"]
        for i, it in enumerate(items, 1):
            unit_note = ""
            if it["unit_raw"] and it["unit_norm"] and it["unit_raw"] != it["unit_norm"]:
                unit_note = f"，原始单位 {it['unit_raw']} 已归一为 {it['unit_norm']}"
            lines.append(
                f"{i}. {it['material_code']} {_flat(it['material_name'], 56)}｜内部附加价 {it['internal_price']} 元/{it['unit_norm']}{unit_note}｜最近业务时间 {it['latest_time'] or '—'}"
            )
        lines.append(f"【说明】{data['unit_note']}。价格仅供成本测算参考，实际领用请以仓库出库为准。")
        return PlanResult("spare_query", "\n".join(lines))

    # ------------------------------------------------------------------ #
    # 故障统计
    # ------------------------------------------------------------------ #
    def _parse_months(self, message: str) -> tuple[str | None, str | None]:
        months: list[str] = []
        for m in re.finditer(r"(20\d{2})\s*[年\-/.]\s*(\d{1,2})\s*月?", message):
            months.append(f"{m.group(1)}-{int(m.group(2)):02d}")
        for m in re.finditer(r"(?<!\d)(\d{1,2})\s*月", message):
            months.append(f"2026-{int(m.group(1)):02d}")
        months = sorted(set(months))
        if not months:
            return None, None
        return months[0], months[-1]

    def _handle_stat(self, message: str) -> PlanResult:
        start_month, end_month = self._parse_months(message)
        equipment_type = next((t for t in EQUIPMENT_TYPES if t in message), None)
        level_match = re.search(r"(Ⅰ级|Ⅱ级|Ⅲ级|I{1,3}级|一级|二级|三级)", message)
        level = normalize_level(level_match.group(1)) if level_match else None

        args = {
            "start_month": start_month,
            "end_month": end_month,
            "equipment_type": equipment_type,
            "level": level,
        }
        result = self.run_tool("statFault", args)
        if not result.ok:
            return PlanResult("fault_analysis", f"故障统计失败：{result.error}", status="error")
        data = result.data
        if data["total_count"] == 0:
            return PlanResult("fault_analysis", "【结论】所选条件下没有故障统计记录，请调整月份或筛选条件。")

        scope_parts = []
        if start_month or end_month:
            scope_parts.append(f"{start_month or '最早'} 至 {end_month or '最新'}")
        if equipment_type:
            scope_parts.append(equipment_type)
        if level:
            scope_parts.append(f"{level}级故障")
        scope = "、".join(scope_parts) or "全部月份"

        lines = [
            f"【结论】{scope}：共发生故障 {data['total_count']} 次，累计停机 {data['total_hours']} 小时（基于 {data['row_count']} 条统计记录）。",
            "【分级统计】",
        ]
        for lv in data["by_level"]:
            lines.append(
                f"- {lv['level']}级故障：{lv['count']} 次，{lv['hours']} 小时，平均 {lv['avg_hours']} 小时/次，"
                f"占次数 {lv['count_share']}%、占时长 {lv['hours_share']}%"
            )
        if data.get("by_type") and not equipment_type:
            lines.append("【设备类型分布（Top）】")
            for t in data["by_type"][:5]:
                lines.append(f"- {t['equipment_type']}：{t['count']} 次，{t['hours']} 小时")

        # 数据洞察：次数占比 vs 时长占比（仅全量分级时给出）
        lv_map = {lv["level"]: lv for lv in data["by_level"]}
        if "Ⅰ" in lv_map and "Ⅲ" in lv_map and lv_map["Ⅲ"]["avg_hours"] > 0:
            ratio = round(lv_map["Ⅰ"]["avg_hours"] / lv_map["Ⅲ"]["avg_hours"], 1)
            lines.append(
                f"【分析】Ⅲ级故障占 {lv_map['Ⅲ']['count_share']}% 的次数却只占 {lv_map['Ⅲ']['hours_share']}% 的时长；"
                f"Ⅰ级单次平均停机 {lv_map['Ⅰ']['avg_hours']} 小时，是Ⅲ级（{lv_map['Ⅲ']['avg_hours']} 小时）的 {ratio} 倍。"
                "只按次数投放检修资源会低估高等级故障影响。"
            )
        lines.append("【口径】数据来自 04_设备故障（2026-10 至 2026-11 月 × 部门 × 设备类型 × 故障级别聚合表）。")
        return PlanResult("fault_analysis", "\n".join(lines))

    # ------------------------------------------------------------------ #
    # 设备查询
    # ------------------------------------------------------------------ #
    def _handle_device(self, message: str, device: str | None) -> PlanResult:
        query = device
        if not query:
            type_hit = next((t for t in EQUIPMENT_TYPES if t in message), None)
            query = type_hit or message
        result = self.run_tool("queryDevice", {"query": query})
        if not result.ok:
            return PlanResult("device_query", f"设备查询失败：{result.error}", status="error")
        data = result.data
        if not data["found"]:
            return PlanResult(
                "device_query",
                f"【结论】设备台账中未找到「{query}」。\n【建议】请确认设备位号（如 SL8、CD11、BM11）或设备名称后重试。",
                status="clarify",
            )
        items = data["items"]
        if data["ambiguous"] and len(items) > 1:
            lines = [f"【结论】「{query}」匹配到 {data['count']} 条设备记录，请补充更精确的位号："]
            for it in items[:6]:
                lines.append(f"- {it['name']}｜{it['type_norm']}｜位号 {it['code']}｜{it['status_text']}")
            return PlanResult("device_query", "\n".join(lines), status="clarify")

        e = items[0]
        lines = [
            f"【结论】{e['name']} 是{e['type_norm']}（设备位号 {e['code']}），当前状态：{e['status_text']}。",
            "【台账信息】",
            f"- 设备类型原始字段：{e['type_raw'] or '—'}（已按位号归一为 {e['type_norm']}）",
            f"- 使用情况：{e['status_text']}",
            f"- 生产厂家：{e['manufacturer'] or '—'}",
            f"- 投用日期：{e['commissioned_date'] or '—'}",
        ]
        if data["count"] > 1:
            lines.append(f"【提示】共有 {data['count']} 条同名记录，以上为第一条。")
        return PlanResult("device_query", "\n".join(lines))

    # ------------------------------------------------------------------ #
    # 标准检索
    # ------------------------------------------------------------------ #
    def _handle_standard(self, message: str, device: str | None) -> PlanResult:
        equipment_type: str | None = None
        if device:
            dev_res = self.run_tool("queryDevice", {"query": device})
            if dev_res.ok and dev_res.data.get("found"):
                equipment_type = dev_res.data["items"][0]["type_norm"]
        if not equipment_type:
            equipment_type = next((t for t in EQUIPMENT_TYPES if t in message), None)
        major = self._detect_major(message)
        keyword = self._extract_keyword(message, device)

        result = self.run_tool(
            "searchStandard",
            {
                "keyword": keyword,
                "equipment_type": equipment_type,
                "major": major,
                "equipment_name": device,
                "top_k": 5,
            },
        )
        if not result.ok:
            return PlanResult("standard_search", f"标准检索失败：{result.error}", status="error")
        data = result.data
        items = data.get("items", [])
        scope = "、".join(x for x in [equipment_type, major] if x) or "全部设备类型与专业"
        if not items:
            return PlanResult(
                "standard_search",
                f"【结论】在{scope}范围内未检索到与「{keyword}」相关的检查标准。\n【建议】换一种说法或补充设备类型后重试。",
                status="clarify",
            )

        hit_note = (
            f"关键词「{keyword}」直接命中 {data['keyword_direct_hits']} 条；经同义扩展命中 {data['keyword_expanded_hits']} 条，"
            f"语义召回 {data['semantic_hits']} 条，重排后返回 {len(items)} 条。"
        )
        lines = [f"【结论】在{scope}范围内检索到 {len(items)} 条相关检查标准。", f"【检索过程】{hit_note}", "【标准条款】"]
        for i, it in enumerate(items, 1):
            tag = {"hybrid": "关键词+语义", "keyword": "关键词", "semantic": "语义召回"}.get(it["match"], it["match"])
            lines.append(
                f"{i}. 第{it['seq']}条《{it['inspect_part']}》（{it['equipment_type']} · {it['equipment_name']} · {it['inspect_major']} · 周期 {it['cycle']}，{tag}）：{_flat(it['standard_text'], 260)}"
            )
        return PlanResult("standard_search", "\n".join(lines))

    # ------------------------------------------------------------------ #
    # 工单链路（四步编排）
    # ------------------------------------------------------------------ #
    def _handle_work_order(self, message: str, device: str | None) -> PlanResult:
        if not device:
            return PlanResult(
                "work_order_draft",
                "【需要澄清】请先提供设备位号或名称（如 SL8、CD11、BM11），我再为您查询标准并生成工单草稿。",
                status="clarify",
            )

        # 第 1 步：查设备
        r1 = self.run_tool("queryDevice", {"query": device})
        if not r1.ok:
            return PlanResult("work_order_draft", f"设备查询失败：{r1.error}", status="error")
        if not r1.data.get("found"):
            return PlanResult(
                "work_order_draft",
                f"【需要澄清】设备台账中没有找到「{device}」，无法生成工单草稿。请确认设备位号是否正确。",
                status="clarify",
            )
        if r1.data.get("ambiguous") and len(r1.data["items"]) > 1:
            names = "、".join(f"{it['name']}({it['code']})" for it in r1.data["items"][:4])
            return PlanResult(
                "work_order_draft",
                f"【需要澄清】「{device}」对应多条设备记录：{names}。请提供完整位号。",
                status="clarify",
            )
        dev = r1.data["items"][0]
        dev_name = dev["name"]
        eq_type = dev["type_norm"]
        major = self._detect_major(message)
        keyword = self._extract_keyword(message, dev_name)

        # 第 2 步：查标准
        r2 = self.run_tool(
            "searchStandard",
            {"keyword": keyword, "equipment_type": eq_type, "major": major, "equipment_name": dev_name, "top_k": 3},
        )
        std_data = r2.data if r2.ok else {}
        std_items = std_data.get("items", [])

        # 第 3 步：查历史工单
        r3 = self.run_tool("findSimilarOrders", {"device_name": dev_name, "fault_desc": keyword, "top_k": 3})
        order_data = r3.data if r3.ok else {}
        order_items = order_data.get("items", [])

        # 第 4 步：生成草稿
        r4 = self.run_tool("draftWorkOrder", {"device_name": dev_name, "content": message})
        draft = None
        draft_error = None
        if r4.ok:
            draft = r4.data.get("draft")
        else:
            draft_error = r4.error

        lines: list[str] = []
        status_line = f"【结论】{dev_name} 为{eq_type}（位号 {dev['code']}，{dev['status_text']}）。"

        if draft:
            owner_text = f"{draft['suggested_owner']}（工号 {draft['owner_no']}）" if draft.get("suggested_owner") else "待定"
            status_line += (
                f"针对“{keyword}”问题，建议按{draft['repair_level']}级起修、{draft['maintenance_level']}级维修处理，"
                f"建议负责人：{owner_text}。"
            )
        lines.append(status_line)
        lines.append("【判定依据】")
        lines.append(
            f"1. 设备台账：{dev_name}（位号 {dev['code']}）属于{eq_type}，状态{dev['status_text']}，"
            f"厂家 {dev['manufacturer'] or '—'}，投用日期 {dev['commissioned_date'] or '—'}。"
        )

        # 标准依据
        if std_items:
            top = std_items[0]
            if std_data.get("keyword_direct_hits", 0) == 0:
                std_line = f"2. 检查标准：关键词「{keyword}」在标准库直接命中 0 条；经同义扩展与语义召回，最相关的是第{top['seq']}条《{top['inspect_part']}》"
            else:
                std_line = f"2. 检查标准：第{top['seq']}条《{top['inspect_part']}》（直接命中 {std_data.get('keyword_direct_hits', 0)} 条中排名第一）"
            std_line += (
                f"（适用 {top['equipment_type']}，{top['inspect_major']}专业，检查周期 {top['cycle']}）：{_flat(top['standard_text'], 180)}"
            )
            lines.append(std_line)
        else:
            lines.append(f"2. 检查标准：未在{eq_type}标准库中检索到与「{keyword}」相关的条款。")

        # 历史依据
        if r3.ok:
            matched_items = order_items
            if matched_items:
                hist_line = (
                    f"3. 历史工单：全库含「{order_data.get('corpus_keyword', '')}」工单 {order_data.get('corpus_hit_count', 0)} 条，"
                    f"{dev_name} 命中 {order_data.get('matched_count', 0)} 条（该设备 2026-10 至 2026-11 共 {order_data.get('device_order_count', 0)} 条工单）："
                )
                lines.append(hist_line)
                for o in matched_items[:3]:
                    lines.append(
                        f"   - {o['start_time']} {_flat(o['project_name'], 46)}（部位：{o['part_name'] or '—'}；负责人：{o['owner_name'] or '—'}；"
                        f"起修{o['repair_level'] or '—'}级/维修{o['maintenance_level'] or '—'}级）"
                    )
                ranking = order_data.get("owner_ranking", [])
                if len(ranking) > 1:
                    rank_text = "、".join(f"{r['name']}(相关{r['matched_count']}条/设备累计{r['device_order_count']}条)" for r in ranking[:3])
                    lines.append(f"   - 负责人排序：{rank_text}；起修/维修等级众数为 {order_data.get('repair_level_mode') or '—'}/{order_data.get('maintenance_level_mode') or '—'}。")
            else:
                lines.append(f"3. 历史工单：{dev_name} 暂无与「{keyword}」匹配的历史工单。")
        else:
            lines.append("3. 历史工单：查询失败，未能给出历史依据。")

        # 草稿
        if draft:
            lines.append("【工单草稿】草稿号 {draft_no}（尚未落库，需人工确认）")
            lines.append(
                f"- 设备：{draft['device_name']}（{draft['device_code']}）｜部位：{draft['part_name']}｜检修项目：{_flat(draft['project_name'], 60)}"
            )
            lines.append(
                f"- 起修等级：{draft['repair_level']}｜维修等级：{draft['maintenance_level']}｜建议负责人：{draft['suggested_owner'] or '待定'}"
                f"（{draft['owner_no'] or '—'}）"
            )
            lines.append("【说明】检修建议仅供辅助决策，是否立即停机请现场按安全规程执行；请班组长确认后才会写入工单库。")
        else:
            lines.append(f"【工单草稿】生成失败：{draft_error or '未知原因'}")

        return PlanResult("work_order_draft", "\n".join(lines), draft=draft)

    # ------------------------------------------------------------------ #
    def _clarify(self) -> PlanResult:
        answer = (
            "【需要更多信息】我可以帮您处理港口设备检修相关问题：\n"
            "1. 设备台账查询：例如“SL8 是什么设备？”\n"
            "2. 检查标准检索：例如“装船机 电气 保护开关的检查标准是什么？”\n"
            "3. 故障统计分析：例如“2026年10月到11月 各故障级别的故障次数和停机时长？”\n"
            "4. 备件查询：例如“限位开关备件价格是多少？”\n"
            "5. 检修建议与工单草稿：例如“SL8 接力尾车北侧下方堵料开关缺失，只剩南侧了，要停机处理吗？”\n"
            "请补充设备位号（如 SL8、CD11、BM11）和具体现象。"
        )
        return PlanResult("clarify", answer, status="clarify")