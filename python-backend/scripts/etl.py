"""数据导入 ETL：从 data/raw 的 xlsx 导入 6 张源表 + 故障统计表到 MySQL（幂等）。

用法:
    .venv\\Scripts\\python.exe -m scripts.etl
    .venv\\Scripts\\python.exe -m scripts.etl --raw-dir data/raw
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import openpyxl  # noqa: E402
from sqlalchemy import delete, insert  # noqa: E402
from sqlalchemy.orm import Session  # noqa: E402

from app.db import SessionLocal  # noqa: E402
from app.models import (  # noqa: E402
    CheckStandard,
    Equipment,
    FaultStat,
    MaintenanceOrder,
    SparePart,
    Staff,
    WorkHour,
)
from app.normalize import (  # noqa: E402
    clean_text,
    normalize_equipment_type,
    normalize_unit,
    parse_date_str,
    parse_datetime_loose,
    parse_owner,
    to_decimal,
    to_int,
)

BATCH = 800


def read_xlsx(path: Path, header_marker: str | None = None) -> list[dict[str, Any]]:
    """读取第一张工作表，定位表头行并跳过末尾「数据行数」汇总行。"""
    wb = openpyxl.load_workbook(path, read_only=True, data_only=True)
    ws = wb[wb.sheetnames[0]]
    rows = list(ws.iter_rows(values_only=True))
    wb.close()

    header_idx = 0
    if header_marker:
        for i, row in enumerate(rows[:12]):
            if row and clean_text(row[0]) == header_marker:
                header_idx = i
                break
    header = [clean_text(c) or "" for c in rows[header_idx]]
    records: list[dict[str, Any]] = []
    for row in rows[header_idx + 1:]:
        if row is None:
            continue
        first = clean_text(row[0]) if row else None
        if not first or "数据行数" in first:
            continue
        padded = list(row) + [None] * (len(header) - len(row))
        records.append(dict(zip(header, padded)))
    return records


def insert_rows(session: Session, model, rows: list[dict[str, Any]]) -> int:
    for i in range(0, len(rows), BATCH):
        session.execute(insert(model), rows[i:i + BATCH])
    return len(rows)


def etl_equipment(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "01_设备台账.xlsx"):
        code = clean_text(r.get("设备位号"))
        name = clean_text(r.get("设备名称"))
        if not code or not name:
            continue
        status = clean_text(r.get("使用情况"))
        rows.append(
            {
                "source_id": clean_text(r.get("设备台账ID")),
                "name": name,
                "code": code,
                "type_raw": clean_text(r.get("设备类型")),
                "type_norm": normalize_equipment_type(code, clean_text(r.get("设备类型"))),
                "manufacturer": clean_text(r.get("生产厂家")),
                "commissioned_date": parse_date_str(r.get("投用日期")),
                "status": status,
                "archive_no": clean_text(r.get("档案编号")),
                "internal_no": clean_text(r.get("内部编号")),
                "address": clean_text(r.get("设备地址")),
                "dept": clean_text(r.get("所属部门")),
                "owner_name": clean_text(r.get("设备负责人")),
                "is_env": clean_text(r.get("是否环保设备")),
                "is_safety": clean_text(r.get("是否安全设备")),
                "structure": clean_text(r.get("设备结构")),
                "remark": clean_text(r.get("备注")),
                "category": clean_text(r.get("设备类别")),
                "part": clean_text(r.get("使用部位")),
                "latest_repair_date": parse_date_str(r.get("最新检修日期")),
                "description": clean_text(r.get("设备描述")),
                "image_url": clean_text(r.get("设备图片路径")),
            }
        )
    return insert_rows(session, Equipment, rows)


def etl_standards(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "19_设备检查项目标准库.xlsx", "序号"):
        seq = to_int(r.get("序号"))
        if seq is None:
            continue
        rows.append(
            {
                "seq": seq,
                "equipment_type": clean_text(r.get("设备类型")),
                "equipment_type_code": clean_text(r.get("设备类型编码")),
                "equipment_name": clean_text(r.get("设备名称")),
                "equipment_code": clean_text(r.get("设备编码")),
                "inspect_part": clean_text(r.get("检查部位")),
                "inspect_item": clean_text(r.get("检查项目")),
                "standard_text": clean_text(r.get("检查标准")),
                "inspect_category": clean_text(r.get("检查类别")),
                "inspect_major": clean_text(r.get("检查专业")),
                "cycle_value": clean_text(r.get("检查周期")),
                "cycle_unit": clean_text(r.get("周期单位")),
                "inspect_date": parse_date_str(r.get("检查日期")),
                "dept_code": clean_text(r.get("部门编码")),
                "dept_name": clean_text(r.get("部门")),
                "operator": clean_text(r.get("录入人")),
            }
        )
    return insert_rows(session, CheckStandard, rows)


def etl_orders(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "14_穿插计划.xlsx", "维修开始时间"):
        start_time = parse_datetime_loose(r.get("维修开始时间"))
        if start_time is None:
            continue
        owner_name, owner_no = parse_owner(r.get("负责人"))
        rows.append(
            {
                "start_time": start_time,
                "device_name": clean_text(r.get("设备名称")),
                "project_name": clean_text(r.get("维修项目名称")),
                "plan_date": parse_date_str(r.get("计划实施日期")),
                "owner_raw": clean_text(r.get("负责人")),
                "owner_name": owner_name,
                "owner_no": owner_no,
                "exec_status": clean_text(r.get("实施状态")),
                "plan_people": to_int(r.get("计划配给人数")),
                "handle_status": clean_text(r.get("处理状态")),
                "part_name": clean_text(r.get("部位名称")),
                "national_check": clean_text(r.get("国检名称")),
                "content": clean_text(r.get("维修内容")),
                "repair_level": clean_text(r.get("起修等级")),
                "submit_time": clean_text(r.get("流程提交时间")),
                "plan_arrange_date": parse_date_str(r.get("计划安排日期")),
                "contract_reason": clean_text(r.get("合同/特殊原因")),
                "worker_category": clean_text(r.get("维修人员类别")),
                "exec_dept": clean_text(r.get("实施部门")),
                "actual_people": to_int(r.get("实际配给人数")),
                "problem_desc": clean_text(r.get("问题描述")),
                "plan_hours": to_decimal(r.get("计划工时")),
                "flow": clean_text(r.get("流程")),
                "major": clean_text(r.get("专业名称")),
                "maintenance_level": clean_text(r.get("维修等级")),
            }
        )
    return insert_rows(session, MaintenanceOrder, rows)


def etl_work_hours(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "17_维修工时明细.xlsx", "单据ID"):
        bill_id = clean_text(r.get("单据ID"))
        if not bill_id or len(bill_id) < 16:
            continue
        rows.append(
            {
                "bill_id": bill_id,
                "order_no": clean_text(r.get("维修单号")) or "",
                "start_time": parse_datetime_loose(r.get("开始时间")),
                "end_time": parse_datetime_loose(r.get("结束时间")),
                "minutes": to_decimal(r.get("工时时长(分钟)")),
                "version": clean_text(r.get("版本号")),
                "creator_id": clean_text(r.get("创建人ID")),
                "created_at": parse_datetime_loose(r.get("创建时间")),
            }
        )
    return insert_rows(session, WorkHour, rows)


def etl_spares(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "15_备件.xlsx", "物料编码"):
        code = clean_text(r.get("物料编码"))
        name = clean_text(r.get("物料名称"))
        if not code or not name or len(code) < 5:
            continue
        unit_raw = clean_text(r.get("计量单位"))
        rows.append(
            {
                "material_code": code,
                "material_name": name,
                "category_code": clean_text(r.get("物料类别编码")),
                "category_name": clean_text(r.get("物料类别名称")),
                "unit_raw": unit_raw,
                "unit_norm": normalize_unit(unit_raw),
                "internal_price": to_decimal(r.get("内部附加价")),
                "outbound_qty": to_decimal(r.get("实际出库数量")),
                "stock_status": clean_text(r.get("出入库状态")),
                "big_category": clean_text(r.get("物料大类")),
                "big_category_name": clean_text(r.get("大类名称")),
                "sub_category": clean_text(r.get("物料小类")),
                "sub_category_name": clean_text(r.get("小类名称")),
                "biz_time": parse_datetime_loose(r.get("业务时间")),
            }
        )
    return insert_rows(session, SparePart, rows)


def etl_staff(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "21_用户人员.xlsx", "用户ID"):
        user_id = clean_text(r.get("用户ID"))
        name = clean_text(r.get("姓名"))
        if not user_id or not name or len(user_id) > 12:
            continue
        rows.append(
            {
                "user_id": user_id,
                "name": name,
                "login_name": clean_text(r.get("登录名")),
                "login_user_id": clean_text(r.get("登录用户ID")),
                "dept_id": clean_text(r.get("部门ID")),
                "dept_code": clean_text(r.get("部门编码")),
                "dept_name": clean_text(r.get("部门名称")),
                "post_id": clean_text(r.get("岗位ID")),
                "post_name": clean_text(r.get("岗位名称")),
                "work_dept_code": clean_text(r.get("工作部门编码")),
                "work_dept_name": clean_text(r.get("工作部门名称")),
                "title": clean_text(r.get("职称")),
                "work_type": clean_text(r.get("工作类型")),
                "phone": clean_text(r.get("联系电话")),
            }
        )
    return insert_rows(session, Staff, rows)


def etl_fault_stats(session: Session, raw_dir: Path) -> int:
    rows = []
    for r in read_xlsx(raw_dir / "04_设备故障.xlsx"):
        month = clean_text(r.get("统计月份"))
        if not month or len(month) != 7:
            continue
        rows.append(
            {
                "month": month,
                "dept_code": clean_text(r.get("部门编号")),
                "dept_name": clean_text(r.get("部门")),
                "equipment_type": clean_text(r.get("设备类型")),
                "is_key": clean_text(r.get("是否重点设备")),
                "fault_level": clean_text(r.get("故障级别")),
                "team": clean_text(r.get("负责班组")),
                "fault_count": to_int(r.get("故障数")),
                "device_count": to_int(r.get("设备数")),
                "fault_hours": to_decimal(r.get("故障时长(小时)")),
                "done_count": to_int(r.get("处理完成数")),
                "open_count": to_int(r.get("未闭环数")),
                "handle_rate": to_decimal(r.get("处理率(%)")),
            }
        )
    return insert_rows(session, FaultStat, rows)


SOURCE_MODELS = [
    Equipment, CheckStandard, MaintenanceOrder, WorkHour, SparePart, Staff, FaultStat,
]


def main() -> None:
    parser = argparse.ArgumentParser(description="导入港口设备真实业务数据到 MySQL")
    parser.add_argument("--raw-dir", default=str(ROOT / "data" / "raw"))
    parser.add_argument("--keep", action="store_true", help="保留已有数据，仅追加（默认先清空源表）")
    args = parser.parse_args()
    raw_dir = Path(args.raw_dir)

    with SessionLocal() as session:
        if not args.keep:
            session.execute(delete(WorkHour))
            session.execute(delete(SparePart))
            session.execute(delete(MaintenanceOrder))
            session.execute(delete(CheckStandard))
            session.execute(delete(Equipment))
            session.execute(delete(Staff))
            session.execute(delete(FaultStat))
            session.commit()

        stats = {
            "设备台账": etl_equipment(session, raw_dir),
            "检查项目标准库": etl_standards(session, raw_dir),
            "历史维修工单": etl_orders(session, raw_dir),
            "维修工时明细": etl_work_hours(session, raw_dir),
            "备件": etl_spares(session, raw_dir),
            "用户人员": etl_staff(session, raw_dir),
            "设备故障统计": etl_fault_stats(session, raw_dir),
        }
        session.commit()

    for name, count in stats.items():
        print(f"  {name:<10} {count:>5} 行")
    print(f"导入完成，共 {sum(stats.values())} 行")


if __name__ == "__main__":
    main()