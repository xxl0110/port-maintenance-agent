# 港口设备检修智能体（Python + Java 双后端 + Vue 3 前端）

面向港口设备检修业务场景的智能体系统，基于真实设备管理数据，提供自然语言问答、检查标准混合检索、历史工单检索、工单草稿生成、故障统计、备件查询、引用回溯、调用轨迹与人工确认闭环。

本仓库将两套后端与一套前端合并为一个单仓库管理：

- `python-backend/`：FastAPI + SQLAlchemy + MySQL + Redis + NumPy 实现
- `java-backend/`：Spring Boot 3 + LangChain4j + JdbcTemplate + MySQL + Redis 实现（毕业设计开题技术路线）
- `frontend/`：Vue 3 + Vite 前端源码，两套后端共用

两套后端共用同一个 MySQL 数据库 `port_maintenance` 与 Redis，REST API 路径、请求响应字段、工具行为与错误码保持一致；同一套前端可无缝切换两套后端。

## 仓库结构

```text
port-maintenance-agent/
├─ python-backend/                 # Python 后端（FastAPI）
│  ├─ app/                         # 后端源码：接口、智能体、检索、缓存、服务
│  ├─ scripts/                     # 建库、ETL、向量索引构建、开发启动
│  ├─ tests/                       # pytest 21 条测试
│  ├─ web/                         # 内嵌的 Vue 3 构建产物
│  ├─ requirements.txt
│  ├─ start.bat
│  └─ README.md
├─ java-backend/                   # Java 后端（Spring Boot 3 + LangChain4j）
│  ├─ src/main/java/com/porthub/maintenance/
│  ├─ src/main/resources/          # application.yml + static/（Vue 3 构建产物）
│  ├─ src/test/java/...            # JUnit 5 12 条测试
│  ├─ scripts/start.ps1
│  ├─ start.bat
│  ├─ pom.xml
│  └─ README.md
├─ frontend/                       # Vue 3 + Vite 前端源码
│  ├─ src/
│  ├─ package.json
│  ├─ vite.config.js
│  └─ index.html
├─ docs/
│  └─ CODE_STRUCTURE.md            # 代码目录、Java 每个包每个类的用处说明
├─ .gitignore
└─ README.md
```

更细的目录说明、Java 各包类职责、Python 各模块说明和前端组件说明见 [docs/CODE_STRUCTURE.md](docs/CODE_STRUCTURE.md)。

## 技术栈

| 模块 | 技术 |
| --- | --- |
| Python 后端 | Python 3.12、FastAPI、Uvicorn、SQLAlchemy 2、PyMySQL、Pydantic 2、Redis、NumPy、OpenAI 兼容 SDK |
| Java 后端 | JDK 21+、Spring Boot 3.5.13、Spring MVC、JdbcTemplate、Spring Data Redis、LangChain4j 0.36.2、BouncyCastle、MySQL Connector/J |
| 数据与缓存 | MySQL 8（`port_maintenance`）、Redis 8（会话记忆与草稿） |
| 前端 | Vue 3.5、Vite 6 |
| 测试 | pytest 21 条、JUnit 5 12 条、HTTP 端到端与双后端对照验证 |

## 核心能力

1. **自然语言问答**：支持设备查询、检查标准检索、相似历史工单、工单草稿、故障统计、备件查询与未知设备澄清。
2. **混合检索**：领域同义词扩展 + 关键词字段加权（0.50）+ 自研 384 维字符 n-gram BLAKE2b 特征哈希向量（0.50），并叠加同设备名、同专业软加权。
3. **受控工具调用**：6 个确定性业务工具（`queryDevice`、`searchStandard`、`findSimilarOrders`、`draftWorkOrder`、`statFault`、`querySpare`），所有事实数据来自数据库。
4. **反幻觉校验**：校验回答中的设备位号、引用来源与工单草稿字段；配置 `LLM_API_KEY` 时走大模型 Function Calling，未配置或调用/校验失败时自动切换本地规则规划器。
5. **草稿—确认闭环**：Agent 只生成草稿并保存于 Redis；班组长或管理员在前端确认后才写入 `work_order` 表并生成唯一工单号，点检员确认返回 403，重复确认保持幂等。
6. **调用轨迹**：每次问答写入 `agent_trace`，记录问题、意图、答案、引用、工具步骤、模式、耗时，可在前端回放。

## 环境准备

- MySQL 8：`127.0.0.1:3306`，数据库 `port_maintenance`，账号与密码通过 `MYSQL_USER` / `MYSQL_PASSWORD` 配置。
- Redis 8：`127.0.0.1:6379/0`。Redis 不可用时后端会自动降级为进程内缓存。
- Python 3.12+、JDK 21+、Maven 3.9+、Node.js 18+（仅开发前端时需要）。

> 原始业务数据（`python-backend/data/raw/*.xlsx`）、向量索引文件（`python-backend/data/index/`）与 `.env` 未提交到仓库：数据包含真实设备、人员与内部价格信息，且 `.env` 可能包含本机密钥。需要重新导入时，将原始 xlsx 放入 `python-backend/data/raw/` 后按下方命令执行。

## 快速启动

### 1. 初始化数据库与数据（Python 后端脚本）

```powershell
Set-Location 'python-backend'
python -m venv .venv
.\.venv\Scripts\activate
pip install -r requirements.txt
Copy-Item .env.example .env
# 将原始业务 xlsx 放入 data\raw\ 后执行：
.\.venv\Scripts\python.exe -m scripts.init_db
.\.venv\Scripts\python.exe -m scripts.etl
.\.venv\Scripts\python.exe -m scripts.build_index
```

### 2. 启动 Python 后端（8000 端口）

```powershell
Set-Location 'python-backend'
.\.venv\Scripts\python.exe -m scripts.run_dev
# 或：powershell -ExecutionPolicy Bypass -File scripts\start.ps1
```

访问 `http://127.0.0.1:8000/`，健康检查 `http://127.0.0.1:8000/api/health`，Swagger 文档 `http://127.0.0.1:8000/docs`。

### 3. 启动 Java 后端（8080 端口）

```powershell
Set-Location 'java-backend'
$env:MYSQL_PASSWORD = '<你的MySQL密码>'
mvn -B -o -DskipTests package
java '-Dfile.encoding=UTF-8' -jar 'target\port-maintenance-agent-java.jar'
# 或：powershell -ExecutionPolicy Bypass -File scripts\start.ps1
```

访问 `http://127.0.0.1:8080/`，健康检查 `http://127.0.0.1:8080/api/health`。

### 4. 启动 Vue 3 前端开发模式（5173 端口）

```powershell
Set-Location 'frontend'
npm install
# 默认代理到 Java 后端 8080
npm run dev
# 如联调 Python 后端 8000：
# $env:VITE_PROXY_TARGET = 'http://127.0.0.1:8000'; npm run dev
```

前端修改后执行 `npm run build`，将 `frontend/dist/` 内容分别复制到 `python-backend/web/` 与 `java-backend/src/main/resources/static/` 即可随对应后端发布。仓库中已包含当前版本的构建产物。

## 配置说明

Python 后端通过 `.env` 读取配置，Java 后端通过 `application.yml` 与环境变量读取配置，主要配置项对应如下：

| Python `.env` | Java 环境变量 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `MYSQL_HOST` / `MYSQL_PORT` | `MYSQL_HOST` / `MYSQL_PORT` | `127.0.0.1` / `3306` | MySQL 地址与端口 |
| `MYSQL_USER` / `MYSQL_PASSWORD` | `MYSQL_USER` / `MYSQL_PASSWORD` | `root` / 需配置 | 数据库账号密码，请通过本机环境变量或配置文件注入 |
| `MYSQL_DATABASE` | `MYSQL_DATABASE` | `port_maintenance` | 业务库名 |
| `REDIS_URL` | `REDIS_URL` | `redis://127.0.0.1:6379/0` | Redis 连接地址 |
| `LLM_BASE_URL` / `LLM_MODEL` | `LLM_BASE_URL` / `LLM_MODEL` | `https://api.deepseek.com/v1` / `deepseek-chat` | OpenAI 兼容接口与模型 |
| `LLM_API_KEY` | `LLM_API_KEY` | 空 | 为空时使用本地规则规划器降级模式 |
| `SESSION_TTL_SECONDS` / `DRAFT_TTL_SECONDS` | `SESSION_TTL_SECONDS` / `DRAFT_TTL_SECONDS` | `7200` / `3600` | 会话记忆与草稿 TTL |
| `AGENT_MAX_STEPS` / `AGENT_HISTORY_TURNS` | `AGENT_MAX_STEPS` / `AGENT_HISTORY_TURNS` | `4` / `6` | 工具调用步数上限与会话记忆轮数 |
| — | `SERVER_PORT` | Python 8000，Java 8080 | 服务端口 |

## REST API

两套后端接口一致：

| 方法与路径 | 说明 |
| --- | --- |
| `GET /api/health` | 健康检查（MySQL、Redis、LLM、向量索引、最大步数） |
| `GET /api/overview` | 各业务表数据量概览 |
| `POST /api/chat` | 智能问答，返回答案、意图、模式、步骤、引用、草稿、校验与耗时 |
| `POST /api/work-orders/confirm` | 确认工单草稿（班组长/管理员，点检员 403） |
| `GET /api/work-orders` / `GET /api/work-orders/{id}` | 工单列表与详情 |
| `GET /api/drafts/{draft_id}` | 草稿查询 |
| `GET /api/traces/{trace_id}` | 调用轨迹查询 |
| `GET /api/sessions/{session_id}/history` / `DELETE /api/sessions/{session_id}` | 会话历史查询与清空 |
| `GET /api/devices/search?q=` | 设备名称/位号联想 |

## 测试

```powershell
# Python：21 条 pytest
Set-Location 'python-backend'
.\.venv\Scripts\python.exe -m pytest tests -q

# Java：12 条 JUnit 5（需本机 JDK 21+ 与 Maven）
Set-Location 'java-backend'
mvn -B -o test
```

当前验证结果：Python 21 passed；Java 12 tests / 0 failures；Java 端到端 HTTP 50/50；Python 与 Java 6 个核心问题对照验证 `PARITY_OK`（`intent / status / mode / degradation_reason / steps / citations / draft / validation / answer` 九字段零差异）。

## 数据说明

业务库共 9 张表：`equipment`（设备台账 270）、`check_standard`（检查标准 611）、`maintenance_order`（历史工单 2900）、`work_hour`（工时明细 4823）、`spare_part`（备件 2207）、`staff`（人员 1697）、`fault_stat`（故障统计 45）、`work_order`（正式工单，初始 0）、`agent_trace`（调用轨迹，初始 0）。

仓库仅保留代码、配置模板与前端构建产物，未包含原始 Excel、向量索引文件、.env 与任何密钥。请使用脱敏后的数据或在本机从业务库重新执行初始化和索引构建。

## 各子工程详细说明

- Python 后端：[python-backend/README.md](python-backend/README.md)
- Java 后端：[java-backend/README.md](java-backend/README.md)
- 代码目录与类说明：[docs/CODE_STRUCTURE.md](docs/CODE_STRUCTURE.md)