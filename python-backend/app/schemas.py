"""API 请求与响应模型。"""
from __future__ import annotations

from datetime import datetime
from typing import Any

from pydantic import BaseModel, ConfigDict, Field


class ChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=2000, description="用户自然语言问题")
    session_id: str | None = Field(default=None, max_length=64)
    device_hint: str | None = Field(default=None, max_length=128, description="扫码/点检异常带入的设备位号")
    role: str = Field(default="点检员", max_length=16)


class Citation(BaseModel):
    type: str
    id: str | int
    title: str
    detail: str = ""
    source: str = ""


class StepInfo(BaseModel):
    step: int
    tool: str
    args: dict[str, Any] = Field(default_factory=dict)
    ok: bool
    summary: str
    elapsed_ms: float = 0.0


class ChatResponse(BaseModel):
    session_id: str
    trace_id: str
    answer: str
    intent: str
    mode: str = Field(description="llm=大模型模式；fallback=本地规则降级模式")
    status: str = Field(description="ok / clarify / error")
    citations: list[Citation] = Field(default_factory=list)
    steps: list[StepInfo] = Field(default_factory=list)
    draft: dict[str, Any] | None = None
    elapsed_ms: int = 0
    degradation_reason: str | None = None
    validation: dict[str, Any] = Field(default_factory=dict)


class ConfirmRequest(BaseModel):
    draft_id: str = Field(min_length=1, max_length=64)
    confirmed_by: str = Field(default="班组长", max_length=32)
    role: str = Field(default="班组长", max_length=16)


class WorkOrderOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: int
    order_no: str
    device_name: str
    device_code: str | None = None
    part_name: str | None = None
    project_name: str | None = None
    content: str | None = None
    repair_level: str | None = None
    maintenance_level: str | None = None
    suggested_owner: str | None = None
    owner_no: str | None = None
    status: str
    source: str
    session_id: str | None = None
    trace_id: str | None = None
    created_by: str | None = None
    confirmed_by: str | None = None
    confirmed_at: datetime | None = None
    created_at: datetime