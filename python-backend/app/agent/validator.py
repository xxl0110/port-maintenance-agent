"""结果校验与幻觉拦截。

三件事：回答里出现的设备位号必须存在于台账；引用必须能回溯到数据库；工单草稿字段必须可核实。
"""
from __future__ import annotations

import re
from datetime import datetime
from typing import Any, Callable

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.models import CheckStandard, Equipment, MaintenanceOrder, SparePart, Staff
from app.normalize import LEVELS

_CODE_RE = re.compile(
    r"\b(?:(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH|DL)\d+(?:-\d+)?|HH00-[A-Z0-9]+(?:-[A-Z0-9]+)+)\b",
    re.IGNORECASE,
)


class ResultValidator:
    def __init__(self, session_factory: Callable[[], Session]):
        self.session_factory = session_factory

    # ---------- 回答文本 ----------
    def find_unknown_device_codes(self, answer: str) -> list[str]:
        tokens = {m.upper() for m in _CODE_RE.findall(answer or "")}
        if not tokens:
            return []
        with self.session_factory() as db:
            known_names = {n.upper() for n in db.scalars(select(Equipment.name)).all() if n}
            known_codes = {c.upper() for c in db.scalars(select(Equipment.code)).all() if c}
        known = known_names | known_codes
        return sorted(t for t in tokens if t not in known)

    # ---------- 引用 ----------
    def validate_citations(self, citations: list[dict[str, Any]]) -> tuple[list[dict[str, Any]], list[str]]:
        issues: list[str] = []
        clean: list[dict[str, Any]] = []
        with self.session_factory() as db:
            for c in citations:
                ctype, cid = c.get("type"), c.get("id")
                ok = True
                if ctype == "standard":
                    ok = db.scalar(select(CheckStandard.id).where(CheckStandard.seq == int(cid))) is not None
                elif ctype == "device":
                    ok = (
                        db.scalar(select(Equipment.id).where(Equipment.name == cid).limit(1)) is not None
                        or db.scalar(select(Equipment.id).where(Equipment.code == cid).limit(1)) is not None
                    )
                elif ctype == "order":
                    # id 形如 SL8@2026-10-01
                    if isinstance(cid, str) and "@" in cid:
                        dev, day = cid.split("@", 1)
                        ok = (
                            db.scalar(
                                select(func.count())
                                .select_from(MaintenanceOrder)
                                .where(
                                    MaintenanceOrder.device_name == dev,
                                    func.date(MaintenanceOrder.start_time) == day,
                                )
                            )
                            or 0
                        ) > 0
                elif ctype == "spare":
                    ok = db.scalar(select(SparePart.id).where(SparePart.material_code == str(cid)).limit(1)) is not None
                if ok:
                    clean.append(c)
                else:
                    issues.append(f"引用校验失败：{ctype}#{cid} 在库中不存在")
        return clean, issues

    # ---------- 工单草稿 ----------
    def validate_draft(self, draft: dict[str, Any], db: Session | None = None) -> list[str]:
        issues: list[str] = []
        own_session = db is None
        if own_session:
            db = self.session_factory()
        try:
            device = db.scalar(select(Equipment).where(Equipment.name == draft.get("device_name", "")).limit(1))
            if device is None:
                issues.append(f"设备「{draft.get('device_name')}」不在设备台账中")
            elif draft.get("device_code") and draft.get("device_code") != device.code:
                issues.append("设备位号与台账不一致")
            if draft.get("repair_level") not in LEVELS:
                issues.append(f"起修等级非法：{draft.get('repair_level')}")
            if draft.get("maintenance_level") not in LEVELS:
                issues.append(f"维修等级非法：{draft.get('maintenance_level')}")
            owner = draft.get("suggested_owner")
            if owner:
                in_staff = db.scalar(select(Staff.id).where(Staff.name == owner).limit(1)) is not None
                in_history = (
                    db.scalar(select(MaintenanceOrder.id).where(MaintenanceOrder.owner_name == owner).limit(1))
                    is not None
                )
                if not (in_staff or in_history):
                    issues.append(f"负责人「{owner}」不在人员库或历史工单中")
            if not draft.get("part_name"):
                issues.append("缺少部位名称")
            if not draft.get("project_name"):
                issues.append("缺少检修项目名称")
        finally:
            if own_session:
                db.close()
        return issues

    @staticmethod
    def now_iso() -> str:
        return datetime.now().isoformat(timespec="seconds")