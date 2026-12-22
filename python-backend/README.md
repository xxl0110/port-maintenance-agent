# 港口设备检修智能体（Python Agent 项目）

面向黄骅港设备管理场景的检修辅助智能体：基于真实设备台账、检查标准、历史工单、备件与故障统计数据，通过 **单 Agent + 6 工具 + 混合检索 + 结果校验 + 降级兜底 + 工单草稿人工确认** 形成「数据输入 → 业务处理 → 信息输出」闭环。

> 说明：毕设开题原题为《基于 LangChain4j 的港口设备检修智能体系统》，本项目同时提供两套同契约实现：
> - **Python 版（本项目）**：FastAPI + SQLAlchemy + MySQL + Redis + OpenAI 兼容 Function Calling；
> - **Java 版（java-backend）**：Spring Boot 3 + LangChain4j，与开题原题技术路线对应。
>
> 两套后端共用 MySQL `port_maintenance` 与 Redis，REST API 契约、工具行为与校验逻辑完全对齐，同一份 Vue 3 前端可任选其一访问。

---

## 1. 技术栈

| 层 | 选型 | 说明 |
| --- | --- | --- |
| Web API | FastAPI + Uvicorn | REST 接口、自动生成 `/docs` |
| ORM / 数据库 | SQLAlchemy 2 + PyMySQL + MySQL 8 | 库名 `port_maintenance`，8 张业务表 |
| 缓存 | Redis 8 + 内存降级 | 会话记忆（TTL 2h）、工单草稿暂存（TTL 1h） |
| 大模型 | OpenAI 兼容协议（DeepSeek 默认） | Function Calling 自主选工具；未配置 Key 或调用失败自动降级 |
| 检索 | 关键词 + 同义扩展 + HashEmbedder 向量 | 自研离线 384 维字符 n-gram 哈希，不依赖外部 Embedding |
| 前端 | Vue 3 + Vite 6 | 源码 `frontend`，构建产物 `web/` 由 FastAPI 托管 |
| 测试 | pytest + httpx TestClient | 21 条用例，覆盖归一化、检索、工具、校验、HTTP 全链路 |

---

## 2. 架构与调用链

```text
浏览器（对话 / 引用与草稿 / 调用轨迹 / 工单记录）
        │  POST /api/chat
        ▼
FastAPI 路由 ──► AgentOrchestrator
        │             ├─ 会话记忆读取（Redis）
        │             ├─ LLM 模式：Function Calling 循环（步数上限 4）
        │             │      └─ 失败 / 校验不通过 → 自动降级
        │             ├─ 降级模式：RulePlanner 规则编排
        │             ├─ ToolRegistry（6 工具）
        │             │      queryDevice｜searchStandard｜findSimilarOrders
        │             │      draftWorkOrder｜statFault｜querySpare
        │             ├─ ResultValidator（位号幻觉 / 引用回溯 / 草稿字段）
        │             ├─ 调用轨迹落库（agent_trace）
        │             └─ 会话记忆写回（Redis）
        ▼
WorkOrderService：草稿确认（RBAC：班组长/管理员）→ 工单落库（work_order）
```

核心设计：

- **业务闭环**：现场描述 → 定位设备台账 → 检索检查标准 → 匹配历史工单 → 生成工单草稿 → 班组长人工确认 → 写入工单库 → 工单记录可查。
- **可回溯**：每条回答附带引用（设备/标准/历史工单/备件/统计）与工具调用轨迹（工具名、参数、结果摘要、耗时）。
- **反幻觉**：校验器拦截回答中不存在于台账的设备位号、库里查不到的引用、字段不可核实的工单草稿；不合格则拦截并降级。
- **人工兜底**：Agent 只能生成 `DRAFT`，点检员确认会被 403 拒绝，必须班组长或管理员确认才落库；同草稿重复确认幂等。
- **可降级**：LLM Key 为空、网络失败、Redis 不可用均自动降级（本地规则规划器 / 进程内缓存），保证离线可演示。

---

## 3. 目录结构

```text
port-maintenance-agent/
├─ app/
│  ├─ main.py                 # FastAPI 装配、静态资源挂载
│  ├─ config.py / db.py       # 配置与数据库会话
│  ├─ models.py / schemas.py  # ORM 模型与接口模型
│  ├─ normalize.py            # 机种、单位、等级、负责人归一与脱敏
│  ├─ cache.py                # Redis 会话/草稿缓存 + 内存降级
│  ├─ agent/
│  │  ├─ orchestrator.py      # 编排：LLM Function Calling + 降级 + 校验 + 轨迹
│  │  ├─ tools.py             # 6 个工具实现与 OpenAI schema
│  │  ├─ fallback.py          # 规则规划器与回答模板
│  │  ├─ validator.py         # 设备位号 / 引用 / 草稿校验
│  │  └─ prompts.py           # 系统提示词
│  ├─ retrieval/
│  │  ├─ synonyms.py          # 领域同义词与设备码抽取
│  │  ├─ embedder.py          # HashEmbedder / OpenAIEmbedder
│  │  ├─ index.py             # 向量索引 npz 读写与检索
│  │  └─ hybrid.py            # 关键词 + 同义扩展 + 语义混合检索
│  ├─ api/routes.py           # REST 接口
│  └─ services/work_order_service.py  # 工单确认落库与查询
├─ scripts/
│  ├─ init_db.py              # 建库建表（幂等）
│  ├─ etl.py                  # 读 data/raw/*.xlsx 清洗入库（幂等）
│  ├─ build_index.py          # 构建标准向量索引
│  ├─ run_dev.py              # 本地启动
│  └─ start.ps1               # 一键启动（检查 Redis 并打开浏览器）
├─ web/                       # Vue 3 构建产物（index.html + assets/，由 FastAPI 直接托管）
├─ tests/                     # pytest 用例
├─ data/raw/                  # 源数据 xlsx（副本）
├─ data/index/                # 标准向量索引（611 × 384）
├─ start.bat                  # Windows 双击启动
├─ requirements.txt / requirements-dev.txt
├─ .env / .env.example
└─ README.md
```

---

## 4. 数据说明

数据来自设备管理平台 2026-10 至 2026-11 导出文件（`data/raw/`，21 个 sheet，仅使用其中 6 张 + 故障统计）：

| 表 | 行数 | 关键处理 |
| --- | --- | --- |
| `equipment` | 270 | 表头不在首行（第 5 行识别）；`设备类型` 混规格（如 `8000T/H`），按位号第 3 段归一机种（`ZC00→装船机`、`CD00→翻车机`、`PDJ0→皮带机`、`QL00→取料机`、`DL00→堆料机`、`XL00→卸料小车`） |
| `check_standard` | 611 | 保留检查部位、项目、内容、专业、周期、设备名 |
| `maintenance_order` | 2900 | 过滤末尾「数据行数：xxx」汇总行；负责人拆分为姓名 + 工号 |
| `spare_part` | 2207 | 867 种物料编码按业务时间取最新一条；EA/PC/个/只→件、KG→千克、TO→吨、L→升、M→米 |
| `staff` | 1697 | 人员与历史工单负责人可互相核实 |
| `fault_stat` | 45 | 2026-10 至 2026-11 共 119 次故障、114.84 小时停机：Ⅰ级 8 次 63.0h（均 7.88h）、Ⅱ级 22 次 29.96h、Ⅲ级 89 次 21.88h（次数占 74.8%、时长占 19.1%）；Ⅰ级单次是Ⅲ级 31.5 倍 |
| `work_order` | 初始 0 | 仅由班组长/管理员确认草稿后写入 |
| `agent_trace` | 运行时增长 | 每次问答的意图、回答、引用、步骤、草稿、耗时 |

关键事实（演示会用到）：

- `SL8` 为装船机，位号 `HH00-SC00-ZC00-030-01`，在用，新港船厂，2012-12-01 投用。
- 全库含「堵料」历史工单 25 条；`SL8` 历史工单 138 条，其中含「堵料开关」2 条：`2026-10-01`（部位：接力尾车机构，负责人张工/20000001）与 `2026-10-27`（负责人李工/20000002），起修Ⅲ级、维修Ⅱ级为众数。
- 标准库无「堵料/堵料开关」直接命中；同义扩展 + 语义召回最相关为第 588 条《保护开关有效性检查》（装船机·电气·周期 3 月），随后 570、561、579 为同机种同条款（适用 SL5/SL4/SL6）。

---

## 5. 快速启动

前置：Python 3.12、MySQL 8（服务 `MySQL80`，端口 3306）、Redis 8（127.0.0.1:6379）。数据库账号在 `.env` 配置（库 `port_maintenance`），请勿使用弱口令。

### 一键启动（推荐）

双击项目根目录 `start.bat`（或 PowerShell 执行 `powershell -ExecutionPolicy Bypass -File scripts\start.ps1`）：自动检查并拉起 Redis，打开浏览器访问 `http://127.0.0.1:8000`。

手动启动：

```powershell
Set-Location 'python-backend'
# 0) 确认 Redis（已运行可跳过）
& 'D:\redis\redis-cli.exe' ping
# 若未运行：
Start-Process 'D:\redis\RedisService.exe' -ArgumentList 'run','-c','D:\redis\redis.windows.conf','--dir','D:\redis\data','--foreground' -WindowStyle Hidden

# 1) 依赖（首次或环境重建时）
$env:UV_DEFAULT_INDEX='https://mirrors.huaweicloud.com/repository/pypi/simple'
uv pip install --python .venv\Scripts\python.exe -r requirements-dev.txt

# 2) 初始化 → 导数 → 建索引（均幂等，可重复执行）
.\.venv\Scripts\python.exe -X utf8 -m scripts.init_db
.\.venv\Scripts\python.exe -X utf8 -m scripts.etl
.\.venv\Scripts\python.exe -X utf8 -m scripts.build_index

# 3) 启动服务
.\.venv\Scripts\python.exe -X utf8 -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

访问：

- 前端对话界面（Vue 3）：`http://127.0.0.1:8000/`
- Swagger 文档：`http://127.0.0.1:8000/docs`

### Vue 3 前端与 Java 版

- **Vue 3 源码**：`frontend`（Vue 3.5 + Vite 6）。开发模式 `npm run dev`（5173 端口），代理目标通过 `VITE_PROXY_TARGET` 指定：默认 `http://127.0.0.1:8080`（Java），设为 `http://127.0.0.1:8000` 即联调 Python 版。修改后 `npm run build`，将 `dist/` 内容同步复制到本项目的 `web/` 与 Java 项目的 `src/main/resources/static/`。
- **Java 版（Spring Boot 3 + LangChain4j）**：`java-backend`，默认端口 8080，可双击 `start.bat` 启动，页面 `http://127.0.0.1:8080/`，详见该目录 `README.md`。两套后端可同时运行，前端交互与数据完全一致。

> Redis 注册为 Windows 系统服务需管理员权限，可右键「以管理员身份运行」`D:\redis\install-redis-service.bat`。当前已注册当前用户登录触发的计划任务 `Redis-Server`，并可通过 `start.bat` 拉取。

---

## 6. 演示问题与预期结果

| 问题 | 意图 | 预期 |
| --- | --- | --- |
| SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？ | `work_order_draft` | 4 步工具全成功；引用设备 SL8、标准 588/570/561、历史工单 2 条；全库含堵料 25 条、SL8 命中 2 条；草稿部位「接力尾车机构」、起修Ⅲ/维修Ⅱ、建议负责人张工（20000001） |
| 2026年10月到11月各故障级别的故障次数和停机时长？ | `fault_analysis` | 119 次 / 114.84 小时，分级别与分机型明细及「只按次数投放资源会低估高等级故障」的分析 |
| 装船机 电气 保护开关的检查标准是什么？ | `standard_search` | 关键词直接命中 74 条，重排 Top5：588/570/561/579/268 |
| 限位开关备件价格是多少？ | `spare_query` | 精确命中 3 种物料，Top1 `10131606` 限位开关，565.82 元/件 |
| 查一下 SL8 的设备台账 | `device_query` | 装船机、位号、在用、厂家、投用日期 |
| SL999 堵料开关缺失怎么办 | `work_order_draft` / `clarify` | 提示台账无此设备、不生成草稿不落库，校验不误报用户输入位号 |

前端角色切换在对话区顶部：**点检员**只能提问与查看草稿；**班组长 / 管理员**可点击「确认提交工单」，成功后右侧「工单记录」出现 `WO-YYYYMMDD-XXXX`。点检员点击确认会被后端 403 拦截并提示。

---

## 7. Agent 设计细节

### 7.1 六个工具

| 工具 | 作用 | 关键约束 |
| --- | --- | --- |
| `queryDevice` | 按名称/位号/机种查设备台账 | 精确优先，其次模糊；`SL999` 返回 `found=false` |
| `searchStandard` | 混合检索检查标准（可按机种、专业过滤） | 关键词 + 同义扩展 + 向量语义，融合排序 |
| `findSimilarOrders` | 按设备 + 故障描述检索历史工单并统计负责人/等级众数 | 用最长领域词（如「堵料开关」）筛候选，避免「限位开关」等同组泛词污染；负责人按匹配条数 + 设备累计工单量排序 |
| `draftWorkOrder` | 生成工单草稿 | 校验设备/负责人/等级；只写 Redis 草稿，不落库 |
| `statFault` | 故障次数、停机时长、分级/分机型统计 | 数据来自 04 故障统计聚合表 |
| `querySpare` | 备件价格与单位查询 | 按物料编码取最新记录；关键词精确命中优先，否则同义放宽 |

### 7.2 混合检索

1. 查询预处理：设备位号抽取、别名词典扩展（如「堵料开关」→ 保护开关/料位/料流…）、停用词过滤。
2. 关键词通道：在标准项目/部位/内容中统计直接命中与扩展命中。
3. 语义通道：`HashEmbedder` 对字符 1/2/3-gram 做 blake2b 带符号哈希（384 维，L2 归一），与离线构建的标准索引 `standard_index.npz` 做余弦相似度。
4. 融合重排：关键词权重 + 扩展命中 + 向量分数，按机种/专业硬过滤后返回 Top-K 及命中词解释。

### 7.3 校验与降级

- `ResultValidator.find_unknown_device_codes`：回答中的位号必须在台账中；用户自己问题里出现的位号（如 `SL999`）允许在澄清话术中回显。
- `validate_citations`：设备、标准条号、`设备@日期` 工单、物料编码均回库核验。
- `validate_draft`：设备必须存在、位号一致、等级为 Ⅰ/Ⅱ/Ⅲ、负责人必须在人员库或历史工单中、部位/项目非空。
- 降级触发：未配置 `LLM_API_KEY`、LLM 调用异常、校验拦截，均切到 `RulePlanner` 并返回 `degradation_reason`；历史与草稿在 Redis 不可用时切到进程内缓存。

---

## 8. API 一览

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/` | 前端对话界面 |
| GET | `/api/health` | MySQL / Redis / 向量索引 / 运行模式检查 |
| GET | `/api/overview` | 各表数据量与模式概览 |
| POST | `/api/chat` | 对话入口：`{message, session_id?, device_hint?, role?}` |
| POST | `/api/work-orders/confirm` | 确认草稿落库：`{draft_id, confirmed_by, role}`；点检员 403、草稿过期 404、字段非法 422；幂等 |
| GET | `/api/work-orders` | 已确认工单列表（`status`、`limit`、`offset`） |
| GET | `/api/work-orders/{id}` | 工单详情 |
| GET | `/api/drafts/{draft_id}` | 读取草稿/确认状态 |
| GET | `/api/traces/{trace_id}` | 回放调用轨迹 |
| GET | `/api/sessions/{session_id}/history` | 读取会话记忆 |
| DELETE | `/api/sessions/{session_id}` | 清空会话记忆 |
| GET | `/api/devices/search?q=` | 设备位号联想 |

示例：

```powershell
$body = @{ message = 'SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？'; role = '点检员' } | ConvertTo-Json
$resp = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8000/api/chat' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
$resp.draft.draft_id
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8000/api/work-orders/confirm' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes((@{ draft_id = $resp.draft.draft_id; confirmed_by = '班组长'; role = '班组长' } | ConvertTo-Json)))
```

---

## 9. 配置说明（`.env`）

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `MYSQL_*` | 127.0.0.1:3306 root / `port_maintenance` | 数据库连接 |
| `REDIS_URL` | `redis://127.0.0.1:6379/0` | 会话与草稿缓存 |
| `SESSION_TTL_SECONDS` / `DRAFT_TTL_SECONDS` | 7200 / 3600 | 会话记忆、草稿有效期 |
| `LLM_BASE_URL` / `LLM_MODEL` / `LLM_API_KEY` | DeepSeek / `deepseek-chat` / 空 | Key 为空走本地规则模式；填 Key 即启用大模型 Function Calling；豆包方舟等兼容协议改 Base URL 与 Model 即可 |
| `EMBEDDING_PROVIDER` | `hash` | `hash` 离线；`openai` 可接远程 Embedding（需配套 `EMBEDDING_*`） |
| `AGENT_MAX_STEPS` | 4 | 单次回答工具调用步数上限（主链路正好 4 步） |
| `AGENT_HISTORY_TURNS` | 6 | 会话记忆保留轮数 |

`.env` 已被 `.gitignore` 忽略，请勿提交；`.env.example` 为脱敏模板。

---

## 10. 测试

```powershell
Set-Location 'python-backend'
.\.venv\Scripts\python.exe -X utf8 -m pytest tests -q
```

当前结果：**21 passed**（归一化 5、检索 4、工具 5、校验 3、HTTP 端到端 4）。端到端测试会真实走对话 → 草稿 → 403 → 确认落库 → 幂等 → 清理，用例结束自动删除测试工单与轨迹、清空测试会话，不污染业务数据。

---

## 11. 已知边界与待确认

1. **大模型接入**：当前 `.env` 中 `LLM_API_KEY` 为空，运行在本地规则模式；填入密钥后即切换为 LLM Function Calling（默认 DeepSeek，可改豆包方舟）。两套模式共用同一套工具、校验器与轨迹记录。
2. **数据脱敏**：源数据包含真实姓名、工号与内部价格，仅限本机/答辩脱敏环境使用；对外演示前建议按实习单位要求脱敏（`normalize.mask_phone` 已提供，人员查询接口尚未开放）。
3. **Redis 系统服务**：计划任务 `Redis-Server` 随用户登录自启；如需系统级服务， administrator 运行 `D:\redis\install-redis-service.bat`。
4. **题目与语言**：开题原题为 LangChain4j，本目录为 Python 对照实现；Java 版（`java-backend`）已按 LangChain4j 完成同契约实现，答辩可按需选用任意一套或对照演示，题目名称与实现技术栈已保持一致。