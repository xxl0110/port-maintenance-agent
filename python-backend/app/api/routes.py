"""REST API 路由。"""
from __future__ import annotations

from typing import Any

from fastapi import APIRouter, HTTPException, Query, Request
from sqlalchemy import func, or_, select, text

from app.db import SessionLocal
from app.models import (
    CheckStandard,
    Equipment,
    FaultStat,
    MaintenanceOrder,
    SparePart,
    Staff,
    WorkHour,
    WorkOrder,
)
from app.schemas import ChatRequest, ChatResponse, ConfirmRequest, WorkOrderOut

router = APIRouter(prefix="/api", tags=["api"])


@router.get("/health", summary="健康检查")
def health(request: Request) -> dict[str, Any]:
    orch = request.app.state.orchestrator
    db_ok, db_error = True, None
    try:
        with SessionLocal() as db:
            db.execute(text("SELECT 1"))
    except Exception as exc:  # noqa: BLE001
        db_ok, db_error = False, str(exc)
    index = orch.retriever.index
    return {
        "status": "ok" if db_ok else "degraded",
        "mysql": db_ok,
        "mysql_error": db_error,
        "cache_backend": orch.cache.backend,
        "cache_ok": orch.cache.ping(),
        "llm_enabled": orch.llm is not None,
        "llm_model": orch.settings.llm_model if orch.llm is not None else None,
        "embedding_backend": orch.retriever.embedder.name,
        "vector_index_size": index.size if index is not None else 0,
        "max_steps": orch.settings.agent_max_steps,
    }


@router.get("/overview", summary="数据概览")
def overview(request: Request) -> dict[str, Any]:
    orch = request.app.state.orchestrator
    with SessionLocal() as db:
        counts = {
            "equipment": db.scalar(select(func.count()).select_from(Equipment)) or 0,
            "check_standard": db.scalar(select(func.count()).select_from(CheckStandard)) or 0,
            "maintenance_order": db.scalar(select(func.count()).select_from(MaintenanceOrder)) or 0,
            "work_hour": db.scalar(select(func.count()).select_from(WorkHour)) or 0,
            "spare_part": db.scalar(select(func.count()).select_from(SparePart)) or 0,
            "staff": db.scalar(select(func.count()).select_from(Staff)) or 0,
            "fault_stat": db.scalar(select(func.count()).select_from(FaultStat)) or 0,
            "work_order": db.scalar(select(func.count()).select_from(WorkOrder)) or 0,
        }
    return {
        "counts": counts,
        "mode": "llm" if orch.llm is not None else "fallback",
        "cache_backend": orch.cache.backend,
        "vector_index_size": orch.retriever.index.size if orch.retriever.index is not None else 0,
    }


@router.post("/chat", response_model=ChatResponse, summary="对话（Agent 编排入口）")
def chat(req: ChatRequest, request: Request) -> dict[str, Any]:
    if not req.message.strip():
        raise HTTPException(status_code=422, detail="消息内容不能为空")
    orch = request.app.state.orchestrator
    return orch.handle(
        message=req.message.strip(),
        session_id=req.session_id,
        device_hint=(req.device_hint or "").strip() or None,
        role=req.role or "点检员",
    )


@router.post("/work-orders/confirm", response_model=WorkOrderOut, summary="确认工单草稿并落库")
def confirm_work_order(req: ConfirmRequest, request: Request) -> WorkOrder:
    svc = request.app.state.work_order_service
    try:
        return svc.confirm(req.draft_id, req.confirmed_by, req.role)
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except LookupError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@router.get("/work-orders", response_model=list[WorkOrderOut], summary="工单列表")
def list_work_orders(
    request: Request,
    status: str | None = Query(default=None),
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
) -> list[WorkOrder]:
    return request.app.state.work_order_service.list(status=status, limit=limit, offset=offset)


@router.get("/work-orders/{order_id}", response_model=WorkOrderOut, summary="工单详情")
def get_work_order(order_id: int, request: Request) -> WorkOrder:
    order = request.app.state.work_order_service.get(order_id)
    if order is None:
        raise HTTPException(status_code=404, detail="工单不存在")
    return order


@router.get("/drafts/{draft_id}", summary="读取工单草稿")
def get_draft(draft_id: str, request: Request) -> dict[str, Any]:
    draft = request.app.state.cache.load_draft(draft_id)
    if draft is None:
        raise HTTPException(status_code=404, detail="草稿不存在或已过期")
    return draft


@router.get("/traces/{trace_id}", summary="回放调用轨迹")
def get_trace(trace_id: str, request: Request) -> dict[str, Any]:
    trace = request.app.state.orchestrator.get_trace(trace_id)
    if trace is None:
        raise HTTPException(status_code=404, detail="轨迹不存在")
    return trace


@router.get("/sessions/{session_id}/history", summary="读取会话记忆")
def get_history(session_id: str, request: Request) -> dict[str, Any]:
    return {"session_id": session_id, "messages": request.app.state.cache.get_history(session_id)}


@router.delete("/sessions/{session_id}", summary="清空会话记忆")
def clear_session(session_id: str, request: Request) -> dict[str, Any]:
    request.app.state.cache.clear_history(session_id)
    return {"ok": True}


@router.get("/devices/search", summary="设备联想（扫码/输入提示）")
def search_devices(request: Request, q: str = Query(default="", max_length=64), limit: int = Query(default=10, ge=1, le=50)) -> list[dict[str, Any]]:
    with SessionLocal() as db:
        like = f"%{q.strip()}%"
        stmt = (
            select(Equipment)
            .where(or_(Equipment.name.like(like), Equipment.code.like(like)))
            .order_by(Equipment.name)
            .limit(limit)
        )
        rows = list(db.scalars(stmt).all())
    return [
        {
            "name": e.name,
            "code": e.code,
            "type_norm": e.type_norm,
            "status_text": "在用" if e.status == "1" else "停用",
        }
        for e in rows
    ]