"""工单业务服务：草稿确认落库、工单查询。Agent 只生成草稿，落库必须经班组长确认。"""
from __future__ import annotations

from datetime import datetime
from typing import Any, Callable
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.agent.validator import ResultValidator
from app.cache import Cache
from app.models import WorkOrder

ALLOWED_CONFIRM_ROLES = {"班组长", "管理员", "admin"}


class WorkOrderService:
    def __init__(self, session_factory: Callable[[], Session], cache: Cache, validator: ResultValidator):
        self.session_factory = session_factory
        self.cache = cache
        self.validator = validator

    @staticmethod
    def _generate_order_no() -> str:
        return f"WO-{datetime.now().strftime('%Y%m%d')}-{uuid4().hex[:4].upper()}"

    def confirm(self, draft_id: str, confirmed_by: str, role: str = "班组长") -> WorkOrder:
        if role not in ALLOWED_CONFIRM_ROLES:
            raise PermissionError("仅班组长或管理员可确认提交工单，点检员只能查看草稿")
        draft = self.cache.load_draft(draft_id)
        if not draft:
            raise LookupError("工单草稿不存在或已过期，请重新发起对话生成")

        # 幂等：同一草稿重复确认直接返回已生成工单
        if draft.get("status") == "CONFIRMED" and draft.get("order_no"):
            with self.session_factory() as db:
                existing = db.scalar(select(WorkOrder).where(WorkOrder.order_no == draft["order_no"]))
                if existing:
                    return existing

        with self.session_factory() as db:
            issues = self.validator.validate_draft(draft, db)
            if issues:
                raise ValueError("草稿校验未通过：" + "；".join(issues))

            order_no = self._generate_order_no()
            for _ in range(5):
                exists = db.scalar(select(WorkOrder.id).where(WorkOrder.order_no == order_no))
                if not exists:
                    break
                order_no = self._generate_order_no()

            order = WorkOrder(
                order_no=order_no,
                device_name=draft["device_name"],
                device_code=draft.get("device_code"),
                part_name=draft.get("part_name"),
                project_name=draft.get("project_name"),
                content=draft.get("content"),
                repair_level=draft.get("repair_level"),
                maintenance_level=draft.get("maintenance_level"),
                suggested_owner=draft.get("suggested_owner"),
                owner_no=draft.get("owner_no"),
                status="CONFIRMED",
                source="AGENT",
                session_id=draft.get("session_id"),
                trace_id=draft.get("trace_id"),
                created_by=draft.get("created_by") or "点检员",
                confirmed_by=confirmed_by,
                confirmed_at=datetime.now(),
            )
            db.add(order)
            db.commit()
            db.refresh(order)

        draft.update(
            {
                "status": "CONFIRMED",
                "order_no": order_no,
                "confirmed_by": confirmed_by,
                "confirmed_at": datetime.now().isoformat(timespec="seconds"),
            }
        )
        self.cache.save_draft(draft_id, draft)
        return order

    def get(self, order_id: int) -> WorkOrder | None:
        with self.session_factory() as db:
            return db.get(WorkOrder, order_id)

    def list(self, status: str | None = None, limit: int = 50, offset: int = 0) -> list[WorkOrder]:
        with self.session_factory() as db:
            stmt = select(WorkOrder).order_by(WorkOrder.created_at.desc(), WorkOrder.id.desc())
            if status:
                stmt = stmt.where(WorkOrder.status == status)
            return list(db.scalars(stmt.offset(offset).limit(min(limit, 200))).all())

    def load_draft(self, draft_id: str) -> dict[str, Any] | None:
        return self.cache.load_draft(draft_id)