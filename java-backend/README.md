# 港口设备检修智能体（Java 版 · Spring Boot 3 + LangChain4j）

面向黄骅港设备管理场景的检修辅助智能体，按开题原题《基于 LangChain4j 的港口设备检修智能体系统》的 Java 技术路线实现：**Spring Boot 3 + LangChain4j Function Calling + Spring JDBC + MySQL + Redis**。

与 Python 版共用同一个 MySQL 业务库 `port_maintenance` 与 Redis，对外 REST API 契约完全一致，Vue 3 前端可无缝切换两套后端。

---

## 1. 技术栈

| 层 | 选型 | 说明 |
| --- | --- | --- |
| 运行环境 | JDK 21+（本机验证 JDK 23） | Maven 编译目标 21 |
| Web 框架 | Spring Boot 3.5.13 | 内嵌 Tomcat，默认端口 8080 |
| 智能体框架 | LangChain4j 0.36.2（`langchain4j-open-ai`） | OpenAI 兼容协议（DeepSeek / 豆包方舟等），Function Calling + 工具调用循环 |
| 数据访问 | Spring JDBC `JdbcTemplate` | 直接映射 8 张业务表，无额外 ORM 开销 |
| 数据库 | MySQL 8（`port_maintenance`） | 与 Python 版共享真实业务数据 |
| 缓存 | Redis（`StringRedisTemplate`）+ 进程内内存降级 | key 与 Python 版一致：`pma:history:*`、`pma:draft:*` |
| 检索 | 关键词 + 同义扩展 + HashEmbedder（BLAKE2b-64 特征哈希） | 与 Python 版向量逐位一致，余弦相似度验证 0.323901 vs 0.3239 |
| 前端 | Vue 3 + Vite（构建产物内置 `static/`） | 源码位于 `frontend/` |
| 测试 | JUnit 5 + Mockito + Spring Boot Test | 12 条用例（单元 + 真实 MySQL/Redis 端到端集成） |

---

## 2. 与 Python 版的关系

```text
                    ┌─ Python 后端 FastAPI  http://127.0.0.1:8000  (python-backend/)
Vue 3 前端（同一份）─┤
                    └─ Java 后端 Spring Boot http://127.0.0.1:8080  (本项目)
                               │
                               ▼
                 MySQL 127.0.0.1:3306 / port_maintenance（共享 8 张表）
                 Redis 127.0.0.1:6379 / 0（共享会话与草稿 key 前缀）
```

- **API 契约一致**：`/api/health`、`/api/overview`、`/api/chat`、`/api/work-orders/confirm`、`/api/work-orders`、`/api/work-orders/{id}`、`/api/drafts/{draft_id}`、`/api/traces/{trace_id}`、`/api/sessions/{session_id}/history`、`DELETE /api/sessions/{session_id}`、`/api/devices/search?q=`。
- **行为一致**：6 个工具（`queryDevice` / `searchStandard` / `findSimilarOrders` / `draftWorkOrder` / `statFault` / `querySpare`）、规则降级规划器、校验器、错误码（422/403/404）与确认幂等均与 Python 版对齐；6 个核心问题在 intent / status / steps / citations / draft / answer 上零差异。
- **可共存**：两套服务可同时运行，Vue 页面任选其一访问；`port_maintenance` 的 `work_order`、`agent_trace` 由两套后端共同读写。

---

## 3. 目录结构

```text
java-backend/
├─ pom.xml
├─ scripts/start.ps1                 # 一键启动：Redis 检查 → 构建 → 打开浏览器 → 运行 jar
├─ start.bat                         # Windows 双击启动
├─ src/main/resources/
│  ├─ application.yml                # 数据源 / Redis / LangChain4j / Agent 配置
│  └─ static/                        # Vue 3 构建产物（index.html + assets/）
├─ src/main/java/com/porthub/maintenance/
│  ├─ PortMaintenanceApplication.java
│  ├─ config/                        # AppProperties、WebConfig
│  ├─ common/ApiException.java       # 业务异常（携带 HTTP 状态码）
│  ├─ domain/                        # Equipment / CheckStandard / MaintenanceOrder / SparePart / FaultStat / Staff
│  ├─ normalize/Normalizer.java      # 机种、单位、等级、负责人归一
│  ├─ retrieval/                     # Synonyms、HashEmbedder、StandardRetriever
│  ├─ repo/DataRepository.java       # JdbcTemplate 数据访问
│  ├─ cache/CacheService.java        # Redis 会话/草稿缓存 + 内存降级
│  ├─ agent/
│  │  ├─ ToolResult.java             # 工具统一返回（ok + data + summary + error）
│  │  ├─ ToolRegistry.java           # 6 个工具实现 + LangChain4j ToolSpecification
│  │  ├─ Validator.java              # 位号幻觉 / 引用回溯 / 草稿字段校验
│  │  ├─ RulePlanner.java            # 规则规划器与回答模板（降级模式）
│  │  └─ Orchestrator.java           # LangChain4j Function Calling 循环 + 降级 + 轨迹落库
│  ├─ service/WorkOrderService.java  # 草稿确认落库（RBAC）与工单查询
│  └─ api/                           # ApiController、GlobalExceptionHandler
└─ src/test/java/com/porthub/maintenance/
   ├─ NormalizerTest.java            # 4 条
   ├─ SynonymsTest.java              # 3 条
   ├─ ValidatorTest.java             # 4 条
   └─ ApiIntegrationTest.java        # 1 条（真实 MySQL + Redis 全链路）
```

---

## 4. 快速启动

前置：JDK 21+、Maven 3.9+、MySQL 8（`127.0.0.1:3306`，库 `port_maintenance` 已由 Python 版 `scripts.init_db` + `scripts.etl` 初始化，账号密码通过 `MYSQL_USER` / `MYSQL_PASSWORD` 配置）、Redis（`127.0.0.1:6379`）。

### 一键启动（推荐）

双击根目录 `start.bat`，或 PowerShell：

```powershell
powershell -ExecutionPolicy Bypass -File '.\scripts\start.ps1'
# 需要重新打包时加 -Build
powershell -ExecutionPolicy Bypass -File '.\scripts\start.ps1' -Build
```

访问：

- 前端页面：`http://127.0.0.1:8080/`
- 健康检查：`http://127.0.0.1:8080/api/health`

### 手动构建与运行

```powershell
Set-Location 'java-backend'
$env:JAVA_HOME = '<你的JDK安装目录>'
$env:MYSQL_PASSWORD = '<你的MySQL密码>'
$env:Path = "$env:JAVA_HOME\bin;" + $env:Path

# 打包（fat jar，约 53MB；Windows 下重新打包前先停掉占用 jar 的 java 进程）
mvn -B -o -DskipTests package

# 运行
& "$env:JAVA_HOME\bin\java.exe" '-Dfile.encoding=UTF-8' -jar 'target\port-maintenance-agent-java.jar'
```

> 说明：如需离线构建，请在 Maven `settings.xml` 中配置本地仓库；首次 `mvn test` 需联网下载测试依赖（去掉 `-o`）。

---

## 5. 配置说明

`application.yml` 全部支持环境变量覆盖，与 Python 版 `.env` 命名对应。启动脚本会自动读取 `java-backend/.env`（已被 `.gitignore` 排除，可只写 `MYSQL_USER=root` 和 `MYSQL_PASSWORD=你的密码`）：

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `SERVER_PORT` | `8080` | 服务端口 |
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_DATABASE` | `127.0.0.1` / `3306` / `port_maintenance` | 数据库连接 |
| `MYSQL_USER` / `MYSQL_PASSWORD` | `root` / 需配置 | 数据库账号密码，请通过环境变量注入 |
| `REDIS_URL` | `redis://127.0.0.1:6379/0` | 会话与草稿缓存 |
| `SESSION_TTL_SECONDS` / `DRAFT_TTL_SECONDS` | `7200` / `3600` | 会话记忆、草稿有效期 |
| `LLM_BASE_URL` / `LLM_MODEL` / `LLM_API_KEY` | `https://api.deepseek.com/v1` / `deepseek-chat` / 空 | Key 为空时走本地规则降级；填写后走 LangChain4j Function Calling |
| `LLM_TIMEOUT_SECONDS` / `LLM_TEMPERATURE` | `30` / `0.1` | LLM 调用参数 |
| `AGENT_MAX_STEPS` / `AGENT_HISTORY_TURNS` | `4` / `6` | 工具步数上限、会话记忆轮数 |

PowerShell 启用大模型示例：

```powershell
$env:LLM_API_KEY = 'sk-...'
$env:LLM_BASE_URL = 'https://api.deepseek.com/v1'   # 豆包方舟等兼容协议替换此处与模型名
$env:LLM_MODEL = 'deepseek-chat'
```

---

## 6. LangChain4j 接入要点

- 模型构建：`OpenAiChatModel.builder().baseUrl(...).apiKey(...).modelName(...).temperature(...).timeout(Duration).maxRetries(1).build()`。
- 工具定义：`ToolRegistry` 用 LangChain4j `ToolSpecification.builder().name(...).description(...).addParameter/addOptionalParameter(name, JsonSchemaProperty.STRING)` 构造 6 个工具 schema；`top_k` 以 STRING 传参后在 `intArg` 中解析。
- 调用循环：`chatModel.generate(List<ChatMessage>, List<ToolSpecification>)` → 若 `AiMessage.toolExecutionRequests()` 非空，逐个本地执行工具并以 `ToolExecutionResultMessage.from(req, json)` 追加消息，最多 `AGENT_MAX_STEPS` 步；达到步数仍无最终回答、LLM 异常或校验不通过时，自动降级至 `RulePlanner` 并记录 `degradation_reason`。
- 轨迹与草稿：`draftWorkOrder` 只写 Redis 草稿（`pma:draft:*`）不落库；回答中的 `{draft_no}` 占位符替换为草稿编号；每次问答落库 `agent_trace`。
- 降级兜底：未配置 `LLM_API_KEY` 时直接使用规则规划器；Redis 初始化 `ping` 失败时 `CacheService` 自动切进程内缓存，`/api/health` 返回 `cache_backend` / `cache_ok` 等与 Python 版一致字段。

---

## 7. 测试与验证

```powershell
Set-Location 'java-backend'
$env:JAVA_HOME = '<你的JDK安装目录>'
$env:MYSQL_PASSWORD = '<你的MySQL密码>'
$env:Path = "$env:JAVA_HOME\bin;" + $env:Path
mvn -B -o test
```

当前结果：**12 tests, 0 failures**。

- `NormalizerTest` 4/4：机种、单位、等级、负责人归一。
- `SynonymsTest` 3/3：领域同义词与设备码抽取。
- `ValidatorTest` 4/4：位号幻觉、引用回溯、草稿字段校验。
- `ApiIntegrationTest` 1/1：随机端口启动完整 Spring 上下文，连接真实 MySQL + Redis，覆盖四步工单链、点检员确认 403、班组长确认落库、重复确认幂等、草稿状态回写、轨迹查询、标准/备件/统计/设备/未知设备问答、空消息 422、设备联想；用例结束自动清理 `work_order`、`agent_trace` 与 `pma:*` Redis key。

与 Python 版的对照验证（`intent / status / mode / degradation_reason / steps / citations / draft / validation / answer` 全部零差异）：6 个核心问题（工单主问题、标准检索、备件、故障统计、设备查询、`SL999` 澄清）输出 `PARITY_OK`；Java 端到端 HTTP 验证 50/50 通过。

---

## 8. 前端联调（Vue 3）

前端源码在 `frontend/`，已构建并分别复制到本项目的 `src/main/resources/static/` 与 Python 项目的 `web/`。如需修改前端：

```powershell
Set-Location 'frontend'
npm install
npm run dev          # http://127.0.0.1:5173 ，默认代理到 Java 8080
# 代理到 Python 8000：
$env:VITE_PROXY_TARGET = 'http://127.0.0.1:8000'; npm run dev

npm run build        # 产物 dist/ 复制到两套后端的静态目录后重启服务
```

---

## 9. 注意事项

1. **数据脱敏**：库内为真实设备与人员数据（姓名、工号、内部价格），仅限本机/答辩脱敏环境使用，对外演示前请按实习单位要求处理。
2. **题目一致性**：Java 版即开题原题《基于 LangChain4j 的港口设备检修智能体系统》的对应实现；Python 版为同一业务契约的对照实现，两者可任选一套答辩演示。
3. **构建注意**：Windows 下重新 `mvn package` 前需先结束正在运行旧 jar 的 java 进程，否则 repackage 重命名失败会产生无主清单的瘦包；`start.ps1` 已检测端口占用避免重复启动。
4. **字符编码**：PowerShell 启动时需将 `-Dfile.encoding=UTF-8` 加单引号，避免参数解析错误；控制台中文乱码不影响 UTF-8 落库与接口返回。