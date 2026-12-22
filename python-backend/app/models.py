"""ORM 模型：6 张源数据表 + 工单表 + Agent 调用轨迹表。"""
from __future__ import annotations

from datetime import datetime
from decimal import Decimal

from sqlalchemy import DateTime, Integer, JSON, Numeric, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from app.db import Base


class Equipment(Base):
    """01 设备台账。设备类型原字段混有规格型号，type_norm 为按位号归一后的机种。"""

    __tablename__ = "equipment"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    source_id: Mapped[str | None] = mapped_column(String(32), index=True)
    name: Mapped[str] = mapped_column(String(64), index=True)
    code: Mapped[str] = mapped_column(String(128), index=True)
    type_raw: Mapped[str | None] = mapped_column(String(128))
    type_norm: Mapped[str | None] = mapped_column(String(32), index=True)
    manufacturer: Mapped[str | None] = mapped_column(String(128))
    commissioned_date: Mapped[str | None] = mapped_column(String(32))
    status: Mapped[str | None] = mapped_column(String(8), index=True)
    archive_no: Mapped[str | None] = mapped_column(String(64))
    internal_no: Mapped[str | None] = mapped_column(String(64))
    address: Mapped[str | None] = mapped_column(String(255))
    dept: Mapped[str | None] = mapped_column(String(64))
    owner_name: Mapped[str | None] = mapped_column(String(64))
    is_env: Mapped[str | None] = mapped_column(String(8))
    is_safety: Mapped[str | None] = mapped_column(String(8))
    structure: Mapped[str | None] = mapped_column(String(32))
    remark: Mapped[str | None] = mapped_column(String(512))
    category: Mapped[str | None] = mapped_column(String(32))
    part: Mapped[str | None] = mapped_column(String(64))
    latest_repair_date: Mapped[str | None] = mapped_column(String(32))
    description: Mapped[str | None] = mapped_column(Text)
    image_url: Mapped[str | None] = mapped_column(String(512))


class CheckStandard(Base):
    """19 设备检查项目标准库：一条标准一个向量。"""

    __tablename__ = "check_standard"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    seq: Mapped[int] = mapped_column(Integer, unique=True, index=True)
    equipment_type: Mapped[str | None] = mapped_column(String(32), index=True)
    equipment_type_code: Mapped[str | None] = mapped_column(String(64))
    equipment_name: Mapped[str | None] = mapped_column(String(64), index=True)
    equipment_code: Mapped[str | None] = mapped_column(String(128))
    inspect_part: Mapped[str | None] = mapped_column(String(128))
    inspect_item: Mapped[str | None] = mapped_column(String(128))
    standard_text: Mapped[str | None] = mapped_column(Text)
    inspect_category: Mapped[str | None] = mapped_column(String(32))
    inspect_major: Mapped[str | None] = mapped_column(String(32), index=True)
    cycle_value: Mapped[str | None] = mapped_column(String(16))
    cycle_unit: Mapped[str | None] = mapped_column(String(16))
    inspect_date: Mapped[str | None] = mapped_column(String(32))
    dept_code: Mapped[str | None] = mapped_column(String(32))
    dept_name: Mapped[str | None] = mapped_column(String(64))
    operator: Mapped[str | None] = mapped_column(String(64))


class MaintenanceOrder(Base):
    """14 穿插计划：历史维修工单（2026-10 至 2026-11）。"""

    __tablename__ = "maintenance_order"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    start_time: Mapped[datetime | None] = mapped_column(DateTime, index=True)
    device_name: Mapped[str | None] = mapped_column(String(64), index=True)
    project_name: Mapped[str | None] = mapped_column(String(512))
    plan_date: Mapped[str | None] = mapped_column(String(32))
    owner_raw: Mapped[str | None] = mapped_column(String(64))
    owner_name: Mapped[str | None] = mapped_column(String(64), index=True)
    owner_no: Mapped[str | None] = mapped_column(String(32))
    exec_status: Mapped[str | None] = mapped_column(String(32))
    plan_people: Mapped[int | None] = mapped_column(Integer)
    handle_status: Mapped[str | None] = mapped_column(String(32))
    part_name: Mapped[str | None] = mapped_column(String(128), index=True)
    national_check: Mapped[str | None] = mapped_column(String(32))
    content: Mapped[str | None] = mapped_column(Text)
    repair_level: Mapped[str | None] = mapped_column(String(8))
    submit_time: Mapped[str | None] = mapped_column(String(32))
    plan_arrange_date: Mapped[str | None] = mapped_column(String(32))
    contract_reason: Mapped[str | None] = mapped_column(String(128))
    worker_category: Mapped[str | None] = mapped_column(String(32))
    exec_dept: Mapped[str | None] = mapped_column(String(32))
    actual_people: Mapped[int | None] = mapped_column(Integer)
    problem_desc: Mapped[str | None] = mapped_column(Text)
    plan_hours: Mapped[Decimal | None] = mapped_column(Numeric(12, 2))
    flow: Mapped[str | None] = mapped_column(String(32))
    major: Mapped[str | None] = mapped_column(String(32), index=True)
    maintenance_level: Mapped[str | None] = mapped_column(String(8))


class WorkHour(Base):
    """17 维修工时明细。"""

    __tablename__ = "work_hour"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    bill_id: Mapped[str] = mapped_column(String(64), index=True)
    order_no: Mapped[str] = mapped_column(String(64), index=True)
    start_time: Mapped[datetime | None] = mapped_column(DateTime)
    end_time: Mapped[datetime | None] = mapped_column(DateTime)
    minutes: Mapped[Decimal | None] = mapped_column(Numeric(12, 2))
    version: Mapped[str | None] = mapped_column(String(8))
    creator_id: Mapped[str | None] = mapped_column(String(32))
    created_at: Mapped[datetime | None] = mapped_column(DateTime)


class SparePart(Base):
    """15 备件：原始明细行，按物料编码聚合查询。"""

    __tablename__ = "spare_part"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    material_code: Mapped[str] = mapped_column(String(32), index=True)
    material_name: Mapped[str] = mapped_column(String(255), index=True)
    category_code: Mapped[str | None] = mapped_column(String(16))
    category_name: Mapped[str | None] = mapped_column(String(32))
    unit_raw: Mapped[str | None] = mapped_column(String(16))
    unit_norm: Mapped[str | None] = mapped_column(String(16))
    internal_price: Mapped[Decimal | None] = mapped_column(Numeric(14, 4))
    outbound_qty: Mapped[Decimal | None] = mapped_column(Numeric(16, 3))
    stock_status: Mapped[str | None] = mapped_column(String(8))
    big_category: Mapped[str | None] = mapped_column(String(32))
    big_category_name: Mapped[str | None] = mapped_column(String(32))
    sub_category: Mapped[str | None] = mapped_column(String(32))
    sub_category_name: Mapped[str | None] = mapped_column(String(32))
    biz_time: Mapped[datetime | None] = mapped_column(DateTime, index=True)


class Staff(Base):
    """21 用户人员。"""

    __tablename__ = "staff"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    user_id: Mapped[str] = mapped_column(String(32), index=True)
    name: Mapped[str] = mapped_column(String(64), index=True)
    login_name: Mapped[str | None] = mapped_column(String(64))
    login_user_id: Mapped[str | None] = mapped_column(String(64))
    dept_id: Mapped[str | None] = mapped_column(String(64))
    dept_code: Mapped[str | None] = mapped_column(String(32))
    dept_name: Mapped[str | None] = mapped_column(String(128))
    post_id: Mapped[str | None] = mapped_column(String(64))
    post_name: Mapped[str | None] = mapped_column(String(32))
    work_dept_code: Mapped[str | None] = mapped_column(String(32))
    work_dept_name: Mapped[str | None] = mapped_column(String(128))
    title: Mapped[str | None] = mapped_column(String(64))
    work_type: Mapped[str | None] = mapped_column(String(32))
    phone: Mapped[str | None] = mapped_column(String(32))


class FaultStat(Base):
    """04 设备故障：按 月 × 部门 × 设备类型 × 级别 聚合的故障统计。"""

    __tablename__ = "fault_stat"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    month: Mapped[str] = mapped_column(String(7), index=True)
    dept_code: Mapped[str | None] = mapped_column(String(16))
    dept_name: Mapped[str | None] = mapped_column(String(64))
    equipment_type: Mapped[str | None] = mapped_column(String(32), index=True)
    is_key: Mapped[str | None] = mapped_column(String(4))
    fault_level: Mapped[str | None] = mapped_column(String(16), index=True)
    team: Mapped[str | None] = mapped_column(String(8))
    fault_count: Mapped[int | None] = mapped_column(Integer)
    device_count: Mapped[int | None] = mapped_column(Integer)
    fault_hours: Mapped[Decimal | None] = mapped_column(Numeric(10, 2))
    done_count: Mapped[int | None] = mapped_column(Integer)
    open_count: Mapped[int | None] = mapped_column(Integer)
    handle_rate: Mapped[Decimal | None] = mapped_column(Numeric(8, 2))


class WorkOrder(Base):
    """检修工单（业务表）：仅由班组长确认草稿后写入。"""

    __tablename__ = "work_order"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    order_no: Mapped[str] = mapped_column(String(32), unique=True, index=True)
    device_name: Mapped[str] = mapped_column(String(64), index=True)
    device_code: Mapped[str | None] = mapped_column(String(128))
    part_name: Mapped[str | None] = mapped_column(String(128))
    project_name: Mapped[str | None] = mapped_column(String(512))
    content: Mapped[str | None] = mapped_column(Text)
    repair_level: Mapped[str | None] = mapped_column(String(8))
    maintenance_level: Mapped[str | None] = mapped_column(String(8))
    suggested_owner: Mapped[str | None] = mapped_column(String(64))
    owner_no: Mapped[str | None] = mapped_column(String(32))
    status: Mapped[str] = mapped_column(String(16), default="CONFIRMED", index=True)
    source: Mapped[str] = mapped_column(String(16), default="AGENT")
    session_id: Mapped[str | None] = mapped_column(String(64), index=True)
    trace_id: Mapped[str | None] = mapped_column(String(64), index=True)
    created_by: Mapped[str | None] = mapped_column(String(64))
    confirmed_by: Mapped[str | None] = mapped_column(String(64))
    confirmed_at: Mapped[datetime | None] = mapped_column(DateTime)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)


class AgentTrace(Base):
    """Agent 调用轨迹：问题、意图、答案、引用、工具步骤、模式、耗时，全部可回放。"""

    __tablename__ = "agent_trace"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    trace_id: Mapped[str] = mapped_column(String(64), unique=True, index=True)
    session_id: Mapped[str] = mapped_column(String(64), index=True)
    question: Mapped[str] = mapped_column(Text)
    intent: Mapped[str | None] = mapped_column(String(32))
    answer: Mapped[str | None] = mapped_column(Text)
    citations: Mapped[list | None] = mapped_column(JSON)
    steps: Mapped[list | None] = mapped_column(JSON)
    draft: Mapped[dict | None] = mapped_column(JSON)
    mode: Mapped[str | None] = mapped_column(String(16))
    status: Mapped[str | None] = mapped_column(String(16))
    elapsed_ms: Mapped[int | None] = mapped_column(Integer)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, index=True)