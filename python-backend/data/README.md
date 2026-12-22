# 数据目录说明

原始业务数据和向量索引文件未提交到仓库，原因是包含真实设备、人员与内部价格等业务信息，且文件体积较大。

本地运行时按以下结构放置：

```text
data/
├─ raw/    # 原始业务 xlsx（01_设备台账.xlsx、19_检查项目标准库.xlsx 等）
└─ index/  # 由 scripts.build_index 生成的 standard_index.npz 与 standard_meta.json
```

放置数据后，在 `python-backend` 目录依次执行：

```powershell
.\.venv\Scripts\python.exe -m scripts.init_db
.\.venv\Scripts\python.exe -m scripts.etl
.\.venv\Scripts\python.exe -m scripts.build_index
```

Java 后端不读取 `data/` 目录，直接使用共享 MySQL 数据库 `port_maintenance`。