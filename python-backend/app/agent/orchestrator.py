"""Agent 核心编排：意图路由 + 工具调用（LLM Function Calling / 规则降级）+ 校验 + 轨迹落库。"""
from __future__ import annotations

import json
import logging
import time
from typing import Any
from uuid import uuid4

from sqlalchemy import select

from app.agent.fallback import RulePlanner
from app.agent.prompts import SYSTEM_PROMPT
from app.agent.tools import ToolRegistry, ToolResult
from app.agent.validator import ResultValidator
from app.cache import Cache
from app.config import Settings
from app.models import AgentTrace

logger = logging.getLogger(__name__)

_MATCH_LABELS = {"hybrid": "关键词+语义", "keyword": "关键词", "semantic": "语义召回"}


class AgentOrchestrator:
    def __init__(
        self,
        settings: Settings,
        session_factory,
        retriever,
        cache: Cache | None = None,
        validator: ResultValidator | None = None,
    ):
        self.settings = settings
        self.session_factory = session_factory
        self.retriever = retriever
        self.cache = cache or Cache(settings)
        self.validator = validator or ResultValidator(session_factory)
        self.registry = ToolRegistry(retriever)
        self.llm = None
        if settings.llm_api_key:
            from openai import OpenAI

            self.llm = OpenAI(
                api_key=settings.llm_api_key,
                base_url=settings.llm_base_url or None,
                timeout=settings.llm_timeout_seconds,
            )

    # ------------------------------------------------------------------ #
    # 主入口
    # ------------------------------------------------------------------ #
    def handle(
        self,
        message: str,
        session_id: str | None = None,
        device_hint: str | None = None,
        role: str = "点检员",
    ) -> dict[str, Any]:
        t0 = time.perf_counter()
        message = (message or "").strip()
        session_id = session_id or uuid4().hex
        trace_id = uuid4().hex

        history = self.cache.get_history(session_id)
        steps: list[dict[str, Any]] = []
        citations: list[dict[str, Any]] = []
        citation_keys: set[tuple[str, str]] = set()
        collected: dict[str, Any] = {"draft": None, "devices": [], "standards": [], "orders": [], "spares": [], "stat": None}

        def add_citation(c: dict[str, Any]) -> None:
            key = (str(c["type"]), str(c["id"]))
            if key not in citation_keys:
                citation_keys.add(key)
                citations.append(c)

        def run_tool(name: str, args: dict[str, Any]) -> ToolResult:
            if len(steps) >= self.settings.agent_max_steps:
                return ToolResult(
                    ok=False,
                    data={},
                    summary="超出最大步数",
                    error=f"已达到最大工具调用步数（{self.settings.agent_max_steps} 步）",
                )
            st = time.perf_counter()
            with self.session_factory() as db:
                res = self.registry.call(name, args, db)
            elapsed = round((time.perf_counter() - st) * 1000, 1)
            steps.append(
                {
                    "step": len(steps) + 1,
                    "tool": name,
                    "args": args,
                    "ok": res.ok,
                    "summary": res.summary if res.ok else (res.error or res.summary),
                    "elapsed_ms": elapsed,
                }
            )
            if res.ok:
                self._collect(name, res.data, add_citation, collected)
            return res

        mode = "llm" if self.llm is not None else "fallback"
        degradation_reason: str | None = None
        answer = ""
        intent = "clarify"
        status = "ok"
        plan_draft = None
        validation_issues: list[str] = []

        def unknown_codes(text: str) -> list[str]:
            # 用户在问题里自己写的位号（如 SL999）被引用到澄清话术里，不算模型幻觉
            upper_msg = (message or "").upper()
            return [
                c for c in self.validator.find_unknown_device_codes(text) if c not in upper_msg
            ]

        # ---------- 1) 大模型模式（失败自动降级） ----------
        if self.llm is not None:
            try:
                answer, intent, status = self._run_llm(message, device_hint, role, history, run_tool)
                unknown = unknown_codes(answer)
                if unknown:
                    raise ValueError(f"校验器拦截：回答包含库中不存在的设备位号 {'、'.join(unknown)}")
            except Exception as exc:  # noqa: BLE001
                logger.warning("LLM 模式失败，切换本地规则降级模式：%s", exc)
                degradation_reason = f"大模型调用或校验失败（{exc}），已切换本地规则模式"
                mode = "fallback"
                steps.clear()
                citations.clear()
                citation_keys.clear()
                collected = {"draft": None, "devices": [], "standards": [], "orders": [], "spares": [], "stat": None}
                answer = ""

        # ---------- 2) 本地规则降级模式 ----------
        if mode == "fallback":
            planner = RulePlanner(run_tool, self.session_factory)
            plan = planner.run(message, device_hint)
            answer, intent, status, plan_draft = plan.answer, plan.intent, plan.status, plan.draft
            unknown = unknown_codes(answer)
            if unknown:
                msg = f"回答包含未识别设备位号：{'、'.join(unknown)}"
                validation_issues.append(msg)

        # ---------- 3) 引用校验 ----------
        clean_citations, cite_issues = self.validator.validate_citations(citations)
        validation_issues.extend(cite_issues)

        # ---------- 4) 工单草稿入库校验 + 暂存 ----------
        draft = collected.get("draft") or plan_draft
        draft_payload: dict[str, Any] | None = None
        if draft:
            draft_issues = self.validator.validate_draft(draft)
            if draft_issues:
                validation_issues.extend(draft_issues)
                draft = None
            else:
                draft_id = f"D{uuid4().hex[:10].upper()}"
                draft_payload = {
                    **draft,
                    "draft_id": draft_id,
                    "status": "DRAFT",
                    "session_id": session_id,
                    "trace_id": trace_id,
                    "created_by": role,
                    "created_at": time.strftime("%Y-%m-%d %H:%M:%S"),
                }
                self.cache.save_draft(draft_id, draft_payload)
                if "{draft_no}" in answer:
                    answer = answer.replace("{draft_no}", draft_id)
                elif draft_id not in answer:
                    answer = (
                        answer.rstrip()
                        + f"\n\n【工单草稿】草稿号 {draft_id}（尚未落库，需班组长确认后才会写入工单库）。"
                    )

        elapsed_ms = int((time.perf_counter() - t0) * 1000)

        # ---------- 5) 调用轨迹落库 ----------
        self._save_trace(
            trace_id=trace_id,
            session_id=session_id,
            question=message,
            intent=intent,
            answer=answer,
            citations=clean_citations,
            steps=steps,
            draft=draft_payload,
            mode=mode,
            status=status,
            elapsed_ms=elapsed_ms,
        )

        # ---------- 6) 会话记忆 ----------
        try:
            self.cache.append_history(session_id, message, answer)
        except Exception as exc:  # noqa: BLE001
            logger.warning("写入会话记忆失败：%s", exc)

        return {
            "session_id": session_id,
            "trace_id": trace_id,
            "answer": answer,
            "intent": intent,
            "mode": mode,
            "status": status,
            "citations": clean_citations,
            "steps": steps,
            "draft": draft_payload,
            "elapsed_ms": elapsed_ms,
            "degradation_reason": degradation_reason,
            "validation": {"passed": not validation_issues, "issues": validation_issues},
        }

    # ------------------------------------------------------------------ #
    # LLM Function Calling 循环
    # ------------------------------------------------------------------ #
    def _run_llm(self, message, device_hint, role, history, run_tool) -> tuple[str, str, str]:
        system = SYSTEM_PROMPT + f"\n当前用户角色：{role}。"
        user_content = message
        if device_hint:
            user_content += f"\n（系统带入上下文：设备位号 {device_hint}）"
        messages: list[dict[str, Any]] = [
            {"role": "system", "content": system},
            *history[-self.settings.agent_history_turns * 2:],
            {"role": "user", "content": user_content},
        ]
        tools = self.registry.schemas()
        used_tools: list[str] = []
        final_content: str | None = None

        for _ in range(self.settings.agent_max_steps + 1):
            resp = self.llm.chat.completions.create(
                model=self.settings.llm_model,
                messages=messages,
                tools=tools,
                tool_choice="auto",
                temperature=self.settings.llm_temperature,
            )
            msg = resp.choices[0].message
            if not msg.tool_calls:
                final_content = (msg.content or "").strip()
                break
            messages.append(
                {
                    "role": "assistant",
                    "content": msg.content or "",
                    "tool_calls": [
                        {
                            "id": tc.id,
                            "type": "function",
                            "function": {"name": tc.function.name, "arguments": tc.function.arguments},
                        }
                        for tc in msg.tool_calls
                    ],
                }
            )
            for tc in msg.tool_calls:
                name = tc.function.name
                try:
                    args = json.loads(tc.function.arguments or "{}")
                except json.JSONDecodeError:
                    result = ToolResult(ok=False, data={}, summary="参数解析失败", error="工具参数不是合法 JSON")
                else:
                    if not isinstance(args, dict):
                        result = ToolResult(ok=False, data={}, summary="参数格式错误", error="工具参数必须是 JSON 对象")
                    else:
                        result = run_tool(name, args)
                        used_tools.append(name)
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": tc.id,
                        "content": json.dumps(
                            {"ok": result.ok, "data": result.data if result.ok else None, "error": result.error},
                            ensure_ascii=False,
                            default=str,
                        ),
                    }
                )
            if len(used_tools) >= self.settings.agent_max_steps:
                break

        if not final_content:
            raise ValueError("模型在最大步数内未给出最终回答")
        return final_content, self._infer_intent(used_tools), ("ok" if used_tools else "clarify")

    @staticmethod
    def _infer_intent(used_tools: list[str]) -> str:
        if "draftWorkOrder" in used_tools:
            return "work_order_draft"
        if "statFault" in used_tools:
            return "fault_analysis"
        if "querySpare" in used_tools:
            return "spare_query"
        if "searchStandard" in used_tools:
            return "standard_search"
        if "queryDevice" in used_tools:
            return "device_query"
        return "clarify"

    # ------------------------------------------------------------------ #
    # 引用与证据收集
    # ------------------------------------------------------------------ #
    def _collect(self, name: str, data: dict[str, Any], add_citation, collected: dict[str, Any]) -> None:
        if name == "queryDevice" and data.get("found"):
            for it in data.get("items", [])[:2]:
                collected["devices"].append(it)
                add_citation(
                    {
                        "type": "device",
                        "id": it["name"],
                        "title": f"{it['name']} · {it['type_norm']}",
                        "detail": f"{it['code']} · {it['status_text']} · {it.get('manufacturer') or '—'}",
                        "source": "01_设备台账",
                    }
                )
        elif name == "searchStandard":
            collected["standards"].append(data)
            for it in data.get("items", [])[:3]:
                add_citation(
                    {
                        "type": "standard",
                        "id": it["seq"],
                        "title": f"标准第{it['seq']}条 · {it['inspect_part']}",
                        "detail": (
                            f"{it['equipment_type']}/{it['equipment_name']} · {it['inspect_major']} · "
                            f"周期{it['cycle']} · {_MATCH_LABELS.get(it['match'], it['match'])}"
                        ),
                        "source": "19_设备检查项目标准库",
                    }
                )
        elif name == "findSimilarOrders":
            collected["orders"].append(data)
            for o in data.get("items", [])[:3]:
                oid = f"{o['device_name']}@{o['start_time']}"
                add_citation(
                    {
                        "type": "order",
                        "id": oid,
                        "title": f"{o['start_time']} {str(o.get('project_name') or '')[:40]}",
                        "detail": (
                            f"部位 {o.get('part_name') or '—'} · 负责人 {o.get('owner_name') or '—'} · "
                            f"起修{o.get('repair_level') or '—'}/维修{o.get('maintenance_level') or '—'}"
                        ),
                        "source": "14_穿插计划",
                    }
                )
        elif name == "draftWorkOrder":
            collected["draft"] = data.get("draft")
        elif name == "querySpare":
            collected["spares"].append(data)
            for it in data.get("items", [])[:3]:
                add_citation(
                    {
                        "type": "spare",
                        "id": it["material_code"],
                        "title": f"{it['material_code']} · {str(it['material_name'])[:40]}",
                        "detail": f"{it['internal_price']} 元/{it['unit_norm']} · 单位归一自 {it['unit_raw']}",
                        "source": "15_备件",
                    }
                )
        elif name == "statFault":
            collected["stat"] = data
            months = data.get("months") or []
            add_citation(
                {
                    "type": "stat",
                    "id": "04",
                    "title": "设备故障统计",
                    "detail": f"{months[0] if months else '最早'} 至 {months[-1] if months else '最新'} · 共 {data['total_count']} 次 / {data['total_hours']} 小时",
                    "source": "04_设备故障",
                }
            )

    # ------------------------------------------------------------------ #
    # 轨迹落库
    # ------------------------------------------------------------------ #
    def _save_trace(self, **kwargs) -> None:
        try:
            with self.session_factory() as db:
                trace = AgentTrace(
                    trace_id=kwargs["trace_id"],
                    session_id=kwargs["session_id"],
                    question=kwargs["question"],
                    intent=kwargs["intent"],
                    answer=kwargs["answer"],
                    citations=kwargs["citations"],
                    steps=kwargs["steps"],
                    draft=kwargs["draft"],
                    mode=kwargs["mode"],
                    status=kwargs["status"],
                    elapsed_ms=kwargs["elapsed_ms"],
                )
                db.add(trace)
                db.commit()
        except Exception as exc:  # noqa: BLE001
            logger.warning("调用轨迹落库失败：%s", exc)

    def get_trace(self, trace_id: str) -> dict[str, Any] | None:
        with self.session_factory() as db:
            t = db.scalar(select(AgentTrace).where(AgentTrace.trace_id == trace_id))
            if t is None:
                return None
            return {
                "trace_id": t.trace_id,
                "session_id": t.session_id,
                "question": t.question,
                "intent": t.intent,
                "answer": t.answer,
                "citations": t.citations or [],
                "steps": t.steps or [],
                "draft": t.draft,
                "mode": t.mode,
                "status": t.status,
                "elapsed_ms": t.elapsed_ms,
                "created_at": t.created_at.isoformat(timespec="seconds") if t.created_at else None,
            }