# 港口设备检修智能体 · 项目代码结构与类说明

> 本文档是 README 风格的代码导读，重点解释每个工程的目录组成、每个包和每个类的职责，以及它们之间的调用关系。  
> 对应工程：Java 版（毕设开题技术路线）、Python 版（同契约对照实现）、Vue 3 前端（两套后端共用）。

---

## 1. 工程总览

| 工程 | 路径 | 技术栈 | 默认端口 | 说明 |
| --- | --- | --- | --- | --- |
| Java 版后端 | `java-backend` | Spring Boot 3.5.13 + LangChain4j 0.36.2 + JdbcTemplate + MySQL + Redis | 8080 | 毕设原题对应实现，内嵌 Vue 构建产物 |
| Python 版后端 | `python-backend` | FastAPI + SQLAlchemy 2 + pymysql + Redis + NumPy + OpenAI SDK | 8000 | 与 Java 版共享数据库、Redis 与 API 契约，内嵌同一份 Vue 构建产物 |
| Vue 3 前端 | `frontend` | Vue 3.5 + Vite 6 | 5173（开发） | 构建产物分别复制到两套后端的静态目录 |

```text
port-maintenance-agent/
├─ java-backend/      # Java 版后端（单模块 Maven 工程）
├─ python-backend/    # Python 版后端 + 数据脚本 + 测试
├─ frontend/          # Vue 3 前端源码工程
├─ docs/              # 项目文档
└─ README.md          # 合并仓库总说明
```

- 两套后端共用 MySQL 数据库 `port_maintenance`（127.0.0.1:3306，账号密码通过环境变量配置）与 Redis（127.0.0.1:6379/0）。
- Redis 键前缀一致：`pma:history:{session_id}`（会话记忆，TTL 7200 秒）、`pma:draft:{draft_id}`（工单草稿，TTL 3600 秒）。
- 业务库共 **9 张表**：7 张源数据表（`equipment`、`check_standard`、`maintenance_order`、`work_hour`、`spare_part`、`staff`、`fault_stat`）+ 1 张正式工单表（`work_order`）+ 1 张 Agent 调用轨迹表（`agent_trace`）。`/api/overview` 统计前除 `agent_trace` 外的 8 张表。
- Java 版和 Python 版 REST API 路径一致：`/api/health`、`/api/overview`、`/api/chat`、`/api/work-orders/confirm`、`/api/work-orders`、`/api/work-orders/{id}`、`/api/drafts/{draft_id}`、`/api/traces/{trace_id}`、`/api/sessions/{session_id}/history`、`DELETE /api/sessions/{session_id}`、`/api/devices/search`。

---

## 2. Java 版：`java-backend`

### 2.1 顶层目录

```text
port-maintenance-agent-java/
├─ pom.xml                               # Maven 依赖、Java 21 编译目标、Spring Boot 打包插件
├─ start.bat                             # Windows 双击启动入口（调用 scripts/start.ps1）
├─ scripts\
│  └─ start.ps1                          # 一键启动脚本：JDK 检测 → Redis 检查/拉起 → 按需构建 → 启动 jar → 打开浏览器
├─ src\main\resources\
│  ├─ application.yml                    # 端口、数据源、Redis、LLM、Agent 参数配置
│  └─ static\                            # Vue 3 构建产物（index.html + assets/），随 jar 一起发布
├─ src\main\java\com\porthub\maintenance\ # Java 业务源码（见 2.3）
├─ src\test\java\com\porthub\maintenance\ # JUnit 5 测试（见 2.5）
├─ target\                               # 构建输出目录（port-maintenance-agent-java.jar）
├─ .gitignore
└─ README.md
```

### 2.2 源码包结构

```text
com.porthub.maintenance
├─ PortMaintenanceApplication.java       # Spring Boot 启动类
├─ config\                               # 配置绑定与 Web 配置
│  ├─ AppProperties.java
│  └─ WebConfig.java
├─ common\                               # 通用异常
│  └─ ApiException.java
├─ domain\                               # 数据库查询结果映射对象（Java record）
│  ├─ Equipment.java
│  ├─ CheckStandard.java
│  ├─ MaintenanceOrder.java
│  ├─ SparePart.java
│  ├─ FaultStat.java
│  └─ Staff.java
├─ normalize\                            # 数据归一化
│  └─ Normalizer.java
├─ retrieval\                            # 同义词、向量编码、标准混合检索
│  ├─ Synonyms.java
│  ├─ HashEmbedder.java
│  └─ StandardRetriever.java
├─ repo\                                 # 数据访问层
│  └─ DataRepository.java
├─ cache\                                # 会话与草稿缓存
│  └─ CacheService.java
├─ agent\                                # Agent 核心：工具、校验、降级规划、编排
│  ├─ ToolResult.java
│  ├─ ToolRegistry.java
│  ├─ Validator.java
│  ├─ RulePlanner.java
│  └─ Orchestrator.java
├─ service\                              # 工单业务服务
│  └─ WorkOrderService.java
└─ api\                                  # REST 接口与全局异常处理
   ├─ ApiController.java
   └─ GlobalExceptionHandler.java
```

### 2.3 每个包与每个类的用处

#### 2.3.1 根包 `com.porthub.maintenance`

| 类 | 注解/类型 | 作用 | 关键入口/说明 |
| --- | --- | --- | --- |
| `PortMaintenanceApplication` | `@SpringBootApplication`、`@EnableConfigurationProperties(AppProperties.class)`、普通类 | Spring Boot 启动类，开启组件扫描、自动配置与配置属性绑定 | `main(String[] args)` 调用 `SpringApplication.run(...)`，启动内嵌 Tomcat；组件扫描覆盖 `com.porthub.maintenance` 下所有包 |

#### 2.3.2 `config` 包：配置与 Web 配置

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `AppProperties` | `@ConfigurationProperties(prefix = "app")`、配置属性类 | 绑定 `application.yml` 中 `app.*` 配置，供各处通过 Spring 注入读取 | 内部静态类 `Redis`（`sessionTtlSeconds`、`draftTtlSeconds`）、`Llm`（`baseUrl`、`apiKey`、`model`、`timeoutSeconds`、`temperature`）、`Agent`（`maxSteps`、`historyTurns`）；外层 `env`；各字段提供 getter/setter |
| `WebConfig` | `@Configuration`、实现 `WebMvcConfigurer` | Web 跨域配置；只对 `/api/**` 开放跨域 | `addCorsMappings(CorsRegistry)`：允许任意来源模式、GET/POST/PUT/DELETE/OPTIONS、任意请求头，预检缓存 3600 秒；静态资源与欢迎页由 Spring Boot 默认的 `classpath:/static/` 机制提供 |

#### 2.3.3 `common` 包：通用异常

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `ApiException` | 继承 `RuntimeException` | 业务异常，携带 HTTP 状态码与 `detail` 消息 | 构造方法 `ApiException(int status, String message)`；`getStatus()` 供 `GlobalExceptionHandler` 生成对应 HTTP 响应；在 `WorkOrderService`、`ApiController`、`Orchestrator` 中抛出 403/404/422/500 |

#### 2.3.4 `domain` 包：数据库查询映射对象

均为 Java `record`（不可变数据载体），由 `DataRepository` 中的 `RowMapper` 在查询时构造，不参与写库。

| 类 | 字段 | 对应表与用途 |
| --- | --- | --- |
| `Equipment` | `id, sourceId, name, code, typeRaw, typeNorm, manufacturer, commissionedDate, status` | `equipment` 设备台账；设备查询、位号校验、草稿设备校验 |
| `CheckStandard` | `id, seq, equipmentType, equipmentName, inspectPart, inspectItem, standardText, inspectMajor, cycleValue, cycleUnit` | `check_standard` 检查标准库；懒加载生成 611 条内存向量、标准检索与引用校验 |
| `MaintenanceOrder` | `id, startTime, deviceName, projectName, ownerName, ownerNo, partName, content, repairLevel, maintenanceLevel, flow, major` | `maintenance_order` 历史维修工单；相似工单、负责人排序、等级众数推荐 |
| `SparePart` | `id, materialCode, materialName, categoryName, unitRaw, unitNorm, internalPrice, outboundQty, bizTime` | `spare_part` 备件明细；备件检索、单位归一展示与去重 |
| `FaultStat` | `id, month, equipmentType, faultLevel, faultCount, faultHours` | `fault_stat` 故障统计；按月份/机种/级别汇总次数与停机时长 |
| `Staff` | `id, userId, name, loginName` | `staff` 人员表；`findStaffByName` 用于草稿负责人存在性校验 |

#### 2.3.5 `normalize` 包：数据归一化

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `Normalizer` | `final class`，静态工具类 | 与 Python 版 `app/normalize.py` 对齐的归一化规则集合 | `cleanText` 清理全角空格与空白；`normalizeEquipmentType(code, rawType)` 按设备位号编码映射机种（翻车机/装船机/取料机/堆料机/皮带机/卸料小车）；`normalizeUnit` 统一备件单位（EA/PC/个/只→件、KG→千克、TO/吨→吨、L→升、M/米→米等）；`parseOwner` 拆分“姓名（工号）”；`maskPhone` 手机号脱敏为前三位+`****`+后四位；`normalizeLevel` 归一为Ⅰ/Ⅱ/Ⅲ；`round` 控制小数位 |

#### 2.3.6 `retrieval` 包：检索与向量

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `Synonyms` | `final class`，静态工具类 | 检修领域同义词扩展与关键词抽取，与 Python 版 `synonyms.py` 保持一致 | `extractDeviceCodes` 抽取设备位号；`expandRelatedTerms` 扩展相关词；`extractTerms` 从问句抽取检索词（同义组优先，中文 n-gram 与英文数字词兜底）；`buildQueryText` 拼出“原问题 + 扩展词”的向量查询文本 |
| `HashEmbedder` | `@Component`、普通类 | 确定性文本向量化：对字符 1/2/3-gram 做带符号哈希，384 维，L2 归一 | `dim()` 返回 384；`embedText(text)` / `embedQuery(text)` 生成向量；`cosine(a,b)` 计算余弦相似度；内部使用 BouncyCastle `Blake2bDigest`，权重单字 0.5、二元组 1.0、三元组 2.0；通过反转摘要字节修正大端/小端差异，使结果与 Python 版一致（同一查询余弦 0.323901 vs 0.3239） |
| `StandardRetriever` | `@Service`、普通类 | 检查标准混合检索与内存向量索引管理 | 构造注入 `DataRepository` 与 `HashEmbedder`；`ensureLoaded()` 双检锁懒加载 611 条标准并生成向量缓存；`indexSize()` 返回索引条数；`refresh()` 清空缓存；`search(keyword, equipmentType, major, equipmentName, topK)` 执行机种/专业过滤、关键词评分、Top40 向量召回与融合排序；权重为关键词 0.50 + 向量 0.50，同设备名 +0.06、同专业 +0.04；内部 `Scored`、`Ranked` record 用于排序 |

#### 2.3.7 `repo` 包：数据访问层

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `DataRepository` | `@Repository`、普通类 | 基于 `JdbcTemplate` + `ObjectMapper` 的统一数据访问层，所有 SQL 参数化绑定 | 设备：`allEquipment`、`equipmentByName`、`equipmentByCode`、`findEquipmentByName`、`findEquipmentByCode`、`searchEquipment`、`equipmentByType`、`equipmentNames`、`equipmentCodes`；标准：`allStandards`、`standardSeqExists`；历史工单：`ordersByDevice`、`countOrdersContaining`、`orderExistsOnDate`、`ownerExistsInOrders`、`firstOwnerNo`；备件：`allSpareParts`、`materialCodeExists`；人员：`findStaffByName`；故障统计：`allFaultStats`；工单：`insertWorkOrder`（`synchronized`，`GeneratedKeyHolder` 取自增主键）、`findWorkOrderByOrderNo`、`findWorkOrderById`、`orderNoExists`、`listWorkOrders`；轨迹：`insertTrace`（citations/steps/draft 以 JSON 字符串存库）、`findTrace`（Jackson 反序列化回结构化 Map）；辅助：`tableCount`（表白名单校验）、`testConnection`、`formatBizTime` |

#### 2.3.8 `cache` 包：会话与草稿缓存

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `CacheService` | `@Service`、普通类 | 封装 Redis 会话历史与草稿读写；Redis 不可用时自动降级为进程内缓存 | 使用 `StringRedisTemplate` 与 `ObjectMapper`；启动时通过 Redis `PING` 判定可用性；`backend()` 返回 `redis` 或 `memory`，`ping()` 返回是否可用；`getHistory` / `appendHistory`（保留 `historyTurns×2` 条、用户消息截 2000 字、助手消息截 4000 字并设置 TTL）/ `clearHistory`；`saveDraft`（含 TTL 重载）、`loadDraft`、`deleteDraft`；内部 `MemEntry` record 与 `ConcurrentHashMap` 实现带过期时间的内存缓存，`degrade` 负责切换并记录日志 |

#### 2.3.9 `agent` 包：智能体核心

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `ToolResult` | `record(boolean ok, Map<String,Object> data, String summary, String error)` | 6 个工具的统一返回结构 | 静态工厂 `ok(data, summary)`、`fail(summary, error)`；`data` 承载结构化业务数据，`summary` 供模型或模板使用，`error` 记录失败原因 |
| `ToolRegistry` | `@Service`、普通类 | 6 个业务工具的定义与唯一执行入口；同时生成 LangChain4j 工具 Schema | `specifications()` 使用 `ToolSpecification.builder()` 为 `queryDevice`、`searchStandard`、`findSimilarOrders`、`draftWorkOrder`、`statFault`、`querySpare` 声明参数；`call(name, args)` 按名称分发到私有方法 `toolQueryDevice` / `toolSearchStandard` / `toolFindSimilarOrders` / `toolDraftWorkOrder` / `toolStatFault` / `toolQuerySpare`；内部包含相似工单打分 `similarOrdersData`、负责人与等级众数统计、备件去重打分，参数解析 `requiredStr` / `optStr` / `intArg`（兼容数字与字符串）等；异常统一转为 `ToolResult.fail`；流程与 Python 版 `tools.py` 对齐 |
| `Validator` | `@Component`、普通类 | 回答校验与反幻觉模块 | `findUnknownDeviceCodes(answer)` 提取疑似位号并与设备名称/位号全集比对；`validateCitations(citations)` 返回 `CitationValidation(clean, issues)`，校验设备、标准、历史工单、备件引用是否存在；`validateDraft(draft)` 校验设备与位号、等级是否属于Ⅰ/Ⅱ/Ⅲ、负责人是否在人员库或历史工单、部位与项目是否为空；`nowIso()` 输出 `yyyy-MM-dd'T'HH:mm:ss` |
| `RulePlanner` | `@Component`、普通类 | 本地规则规划器，未配置大模型密钥或模型/校验失败时的降级路径 | 内部 `@FunctionalInterface RunTool` 封装工具执行回调；`record PlanResult(intent, answer, status, draft)` 及静态工厂 `of`；`run(message, deviceHint, runTool)` 为主入口；私有方法 `resolveDevice`、`classify`、`extractKeyword`、`detectMajor`、`handleSpare`、`parseMonths`、`handleStat`、`handleDevice`、`handleStandard`、`handleWorkOrder`（固定四步：queryDevice→searchStandard→findSimilarOrders→draftWorkOrder）、`clarify`；输出模板与 Python 版 `fallback.py` 对齐 |
| `Orchestrator` | `@Service`、普通类 | Agent 总编排：会话记忆、LangChain4j Function Calling 循环、降级、校验、草稿写缓存、轨迹落库与响应组装 | 构造注入 `AppProperties`、`DataRepository`、`ToolRegistry`、`RulePlanner`、`Validator`、`CacheService`、`StandardRetriever`、`ObjectMapper`；构造时若 `llm.apiKey` 非空则构建 `OpenAiChatModel`（`langchain4j-open-ai`），否则置空并记录降级日志；`handle(message, sessionId, deviceHint, role)` 主流程；`runLlm(...)` 构造 `SystemMessage`、历史消息、`UserMessage`，调用 `chatModel.generate(messages, toolSpecifications)`，处理 `ToolExecutionRequest` 并追加 `ToolExecutionResultMessage`，最多 `maxSteps=4` 步；`unknownCodes` 校验未知位号；内部 `RunState` 保存步骤、引用、草稿等状态，`LlmResult` record；`collect` 将工具数据转为引用；`inferIntent` 由已用工具推断意图；`toolResultJson` 序列化工具结果；`getTrace`、`health`、`overview` 提供查询与健康状态 |

#### 2.3.10 `service` 包：工单业务服务

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `WorkOrderService` | `@Service`、普通类 | 工单草稿确认落库与工单、草稿查询 | 常量 `ALLOWED_CONFIRM_ROLES = {"班组长","管理员","admin"}`；`confirm(draftId, confirmedBy, role)` 为 `synchronized`：角色校验（不符合抛 403）、读草稿（不存在抛 404）、幂等判断（已 CONFIRMED 且工单存在直接返回）、字段校验（失败抛 422）、生成 `WO-yyyyMMdd-xxxx` 工单号并最多重试 5 次、写 `work_order`、回读落库结果、把草稿状态回写为 CONFIRMED；`get(orderId)`、`list(status, limit, offset)`、`loadDraft(draftId)` 提供查询 |

#### 2.3.11 `api` 包：REST 接口与异常处理

| 类 | 注解/类型 | 作用 | 关键方法/说明 |
| --- | --- | --- | --- |
| `ApiController` | `@RestController`、`@RequestMapping("/api")` | 对外 REST API 控制器，与 Python 版路径和返回结构一致 | `health()`、`overview()`、`chat(body)`（message 校验非空且≤2000 字，否则 422）、`confirmWorkOrder(body)`、`listWorkOrders(status, limit, offset)`、`getWorkOrder(orderId)`、`getDraft(draftId)`、`getTrace(traceId)`、`getHistory(sessionId)`、`clearSession(sessionId)`、`searchDevices(q, limit)`；分别委托 `Orchestrator`、`WorkOrderService`、`CacheService`、`DataRepository` |
| `GlobalExceptionHandler` | `@RestControllerAdvice` | 全局异常处理，统一错误响应格式为 `{"detail": "..."}` | `handleApi(ApiException)` 使用异常携带的状态码；`handleBadRequest(...)` 将参数类型错误、请求体不可读、缺少请求参数映射为 422；`handleOther(Exception)` 返回 500；`build(status, detail)` 构造 `ResponseEntity` |

### 2.4 调用关系速览

```text
HTTP 请求
  └─ ApiController
       ├─ /api/chat ───────────────► Orchestrator.handle
       │                                ├─ CacheService.getHistory / appendHistory
       │                                ├─ LangChain4j OpenAiChatModel.generate（配置 LLM_API_KEY 时）
       │                                │    └─ ToolRegistry.call
       │                                ├─ RulePlanner.run（未配置或降级时）
       │                                │    └─ ToolRegistry.call
       │                                ├─ Validator.validateCitations / validateDraft / findUnknownDeviceCodes
       │                                ├─ CacheService.saveDraft / loadDraft
       │                                └─ DataRepository.insertTrace / findTrace
       ├─ /api/work-orders/confirm ─► WorkOrderService.confirm
       │                                ├─ CacheService.loadDraft / saveDraft
       │                                ├─ Validator.validateDraft
       │                                └─ DataRepository.insertWorkOrder / findWorkOrderById
       └─ 查询类接口 ────────────────► CacheService / DataRepository / Orchestrator.getTrace

ToolRegistry
  ├─ queryDevice / querySpare / draftWorkOrder ──► DataRepository（JdbcTemplate → MySQL）
  ├─ searchStandard ──────────────────────────────► StandardRetriever.search
  │                                                    ├─ Synonyms（关键词扩展）
  │                                                    ├─ DataRepository.allStandards
  │                                                    └─ HashEmbedder（向量编码/余弦）
  ├─ findSimilarOrders / statFault ───────────────► DataRepository
  └─ 全部工具返回 ToolResult ──────────────────────► Orchestrator / RulePlanner

基础支撑：
  Normalizer 被 ToolRegistry、Validator 等复用；
  AppProperties 被 CacheService、Orchestrator 等读取；
  ApiException 由业务层抛出，GlobalExceptionHandler 统一转换。
```

### 2.5 测试类（`src/test/java/com/porthub/maintenance/`）

| 测试类 | 用例数 | 覆盖内容 |
| --- | --- | --- |
| `NormalizerTest` | 4 | 设备机种、备件单位、维修等级、负责人拆分等归一规则 |
| `SynonymsTest` | 3 | 领域同义词抽取、设备位号识别与关键词扩展 |
| `ValidatorTest` | 4 | 未知设备位号、引用回溯、草稿字段校验（使用 Mockito mock DataRepository） |
| `ApiIntegrationTest` | 1 | 随机端口启动完整 Spring 上下文，连接真实 MySQL 与 Redis，覆盖四步工单链、点检员 403、班组长确认落库、幂等、草稿回写、轨迹查询、标准/备件/统计/设备/未知设备问答、空消息 422 与设备联想；用例结束清理测试数据 |

合计 12 条 JUnit 测试，`mvn -B -o test` 12 tests / 0 failures。

---

## 3. Python 版：`python-backend`

### 3.1 顶层目录

```text
port-maintenance-agent/
├─ app\                                  # FastAPI 后端源码
├─ scripts\                              # 建库、ETL、建索引、开发启动脚本
├─ tests\                                # pytest 单元测试与端到端测试
├─ data\
│  ├─ raw\                               # 原始业务 xlsx 数据
│  └─ index\                             # standard_index.npz 标准向量索引与元数据
├─ web\                                  # Vue 3 构建产物（由 FastAPI 静态托管）
├─ .env / .env.example                   # 数据库、Redis、LLM 等环境配置
├─ requirements.txt / requirements-dev.txt
├─ start.bat                             # 一键启动入口
└─ README.md
```

### 3.2 `app` 包各模块说明

```text
app/
├─ main.py                               # 应用入口
├─ config.py                             # 配置模型
├─ db.py                                 # 数据库连接与会话
├─ models.py                             # ORM 模型
├─ schemas.py                            # 请求/响应 Pydantic 模型
├─ normalize.py                          # 归一化工具
├─ cache.py                              # Redis 缓存 + 内存降级
├─ api\
│  └─ routes.py                          # REST 路由
├─ services\
│  └─ work_order_service.py              # 工单确认与查询服务
├─ agent\
│  ├─ orchestrator.py                    # Agent 核心编排
│  ├─ tools.py                           # 6 个工具与 ToolRegistry
│  ├─ fallback.py                        # 规则规划器
│  ├─ validator.py                       # 结果校验
│  └─ prompts.py                         # 系统提示词
└─ retrieval\
   ├─ synonyms.py                        # 同义词与关键词抽取
   ├─ embedder.py                        # HashEmbedder / OpenAIEmbedder
   ├─ index.py                           # npz 向量索引
   └─ hybrid.py                          # 混合检索
```

| 文件 | 主要对象 | 作用与说明 |
| --- | --- | --- |
| `main.py` | `lifespan`、`create_app()` | FastAPI 应用入口；`lifespan` 启动阶段加载配置、缓存、向量嵌入器、`VectorIndex`、`StandardRetriever`、`ResultValidator`、`AgentOrchestrator`、`WorkOrderService`；`create_app` 注册 CORS、`/api` 路由、`/assets` 与 `/static` 静态目录，根路径返回 `web/index.html` |
| `config.py` | `Settings(BaseSettings)`、`get_settings()` | 通过 `.env`/环境变量读取 MySQL、Redis、LLM、Embedding、Agent、CORS 等配置；提供 `database_url`、`admin_database_url`、`cors_origin_list` 等属性 |
| `db.py` | `Base`、`engine`、`SessionLocal`、`get_db()` | SQLAlchemy 2 声明式基类、数据库引擎、会话工厂与依赖注入函数 |
| `models.py` | 9 个 ORM 模型类 | `Equipment` 设备台账、`CheckStandard` 检查标准、`MaintenanceOrder` 历史工单、`WorkHour` 工时明细、`SparePart` 备件、`Staff` 人员、`FaultStat` 故障统计、`WorkOrder` 正式工单、`AgentTrace` 调用轨迹；字段定义与 Java 版 JdbcTemplate 使用列对应 |
| `schemas.py` | `ChatRequest`、`Citation`、`StepInfo`、`ChatResponse`、`ConfirmRequest`、`WorkOrderOut` | FastAPI 请求体与响应体的 Pydantic 模型，负责字段校验与序列化 |
| `normalize.py` | `clean_text`、`normalize_equipment_type`、`normalize_unit`、`parse_owner`、`parse_datetime_loose`、`parse_date_str`、`to_decimal`、`to_int`、`mask_phone`、`normalize_level` | 数据清洗与归一化纯函数，被 ETL、工具、校验器复用；规则与 Java 版 `Normalizer` 对应 |
| `cache.py` | `Cache` | Redis 会话记忆与工单草稿缓存；`ping`、`get_json`、`set_json`、`delete`；`get_history` / `append_history`（保留最近 `agent_history_turns*2` 条、TTL 7200 秒）/ `clear_history`；`save_draft` / `load_draft` / `delete_draft`（TTL 3600 秒）；Redis 失败时自动降级进程内字典 |
| `api/routes.py` | 11 个路由函数 | `health`、`overview`、`chat`、`confirm_work_order`、`list_work_orders`、`get_work_order`、`get_draft`、`get_trace`、`get_history`、`clear_session`、`search_devices`；路径、参数校验与错误码与 Java 版 `ApiController` 一致 |
| `services/work_order_service.py` | `WorkOrderService` | `confirm(draft_id, confirmed_by, role)` 角色校验与 403、草稿过期 404、幂等、字段校验 422、生成唯一工单号、写 `work_order` 并回写 Redis 草稿；`get` / `list` / `load_draft` 查询 |

### 3.3 `agent` 包各模块说明

| 文件 | 主要对象 | 作用与说明 |
| --- | --- | --- |
| `agent/orchestrator.py` | `AgentOrchestrator` | 核心编排类：`handle(message, session_id, device_hint, role)` 读取会话历史，根据 `LLM_API_KEY` 是否存在选择 `_run_llm`（OpenAI 兼容 Function Calling，最多 `agent_max_steps=4` 步）或 `RulePlanner` 降级；执行 `ResultValidator` 校验、草稿写入缓存、轨迹落库、历史追加；`get_trace(trace_id)` 查询轨迹；`_collect` 将工具结果转成引用；`_infer_intent` 推断意图 |
| `agent/tools.py` | `QueryDeviceArgs` 等 6 个参数模型、`ToolResult`、`ToolContext`、`ToolSpec`、`ToolRegistry` | 6 个业务工具的实现与注册中心；`ToolRegistry.schemas()` 生成工具 Schema，`call(name, args, db)` 统一校验参数并执行工具；私有工具函数 `_tool_query_device`、`_tool_search_standard`、`_tool_find_similar_orders`、`_tool_draft_work_order`、`_tool_stat_fault`、`_tool_query_spare`；与 Java 版 `ToolRegistry` 行为对齐 |
| `agent/fallback.py` | `PlanResult`、`RulePlanner` | 本地规则规划器：`run(message, device_hint)` 解析设备与意图；`_classify` 按关键词分类（备件、故障统计、工单草稿、标准检索、设备查询、澄清）；`_resolve_device`、`_extract_keyword`、`_detect_major` 做参数抽取；`_handle_spare` / `_handle_stat` / `_handle_device` / `_handle_standard` / `_handle_work_order` / `_clarify` 生成结构化结果与回答模板；与 Java 版 `RulePlanner` 对齐 |
| `agent/validator.py` | `ResultValidator` | `find_unknown_device_codes(answer)` 检查回答中不存在的设备位号；`validate_citations(citations)` 校验引用对象在库中存在；`validate_draft(draft, db)` 校验设备、位号、等级、负责人、部位与项目字段；`now_iso()` 输出 ISO 时间 |
| `agent/prompts.py` | `SYSTEM_PROMPT` | 大模型系统提示词：规定角色、只能基于工具真实数据回答、设备/标准/历史工单/草稿的工具调用顺序与步数上限、引用写法、草稿需人工确认、无关问题引导等约束 |

### 3.4 `retrieval` 包各模块说明

| 文件 | 主要对象 | 作用与说明 |
| --- | --- | --- |
| `retrieval/synonyms.py` | `extract_device_codes`、`expand_related_terms`、`extract_terms`、`build_query_text` | 港口检修领域同义词组、相关扩展词、停用词；从问题中抽取设备位号、同义领域词与 n-gram 关键词，拼接向量查询文本 |
| `retrieval/embedder.py` | `HashEmbedder`、`OpenAIEmbedder`、`create_embedder` | `HashEmbedder` 为默认嵌入器：384 维字符 n-gram BLAKE2b 特征哈希，L2 归一；`OpenAIEmbedder` 为可选 OpenAI 兼容 Embedding 实现；`create_embedder(settings)` 按配置创建实例 |
| `retrieval/index.py` | `VectorIndex` | 标准向量索引：`load` / `save` 读写 `data/index/standard_index.npz`，`search(query_vec, top_k, allowed_ids)` 计算余弦相似度并返回 Top-K（支持候选过滤），`size()` 返回索引条数（当前 611） |
| `retrieval/hybrid.py` | `standard_document_text`、`StandardRetriever` | 混合检索：`search(keyword, equipment_type, major, equipment_name, top_k)` 先按机种/专业过滤范围，再做关键词打分、向量 Top40 召回与融合排序（关键词 0.50 + 向量 0.50，同设备名 +0.06、同专业 +0.04）；返回字段与 Java 版 `StandardRetriever` 一致 |

### 3.5 `scripts` 目录与 `tests`、`data`、`web`

| 路径 | 作用 |
| --- | --- |
| `scripts/init_db.py` | 初始化数据库：创建 `port_maintenance` 库与 ORM 对应的全部表（幂等，可重复执行），执行方式 `.venv\Scripts\python.exe -m scripts.init_db` |
| `scripts/etl.py` | 从 `data/raw/*.xlsx` 读取原始业务数据，清洗归一后批量导入源数据表与故障统计表（幂等），支持 `--raw-dir` 参数 |
| `scripts/build_index.py` | 读取 `check_standard` 全量标准，调用 `standard_document_text` 与嵌入器生成 611 条向量并写入 `data/index/`，供 Python 服务启动加载 |
| `scripts/run_dev.py` | 开发调试启动脚本：在项目根目录调用 uvicorn 启动 `app.main:app`（127.0.0.1:8000） |
| `scripts/start.ps1` | 一键启动脚本：检查虚拟环境、检查并在必要时拉起本机 Redis 服务、启动 Uvicorn 并打开浏览器 |
| `start.bat` | Windows 双击入口，调用 `scripts\start.ps1` |
| `tests/conftest.py` | pytest 公共夹具：测试应用、数据库/Redis 隔离与清理等 |
| `tests/test_normalize.py` | 归一化单元测试（5 条） |
| `tests/test_retrieval.py` | 同义词、向量与混合检索测试（4 条） |
| `tests/test_tools.py` | 6 个工具及草稿生成测试（5 条） |
| `tests/test_validator.py` | 位号、引用与草稿校验测试（3 条） |
| `tests/test_api_e2e.py` | FastAPI HTTP 端到端测试（4 条），覆盖健康检查、问答链路、确认权限与幂等、设备联想等 |
| `data/raw/` | 原始业务 Excel 数据文件 |
| `data/index/standard_index.npz` | 标准向量矩阵与标准序号映射（611×384），`standard_meta.json` 记录元信息 |
| `web/` | Vue 3 构建产物，FastAPI 挂载为静态目录，根路径返回 `index.html` |

pytest 合计 21 条用例（5+4+5+3+4），全部通过。

---

## 4. Vue 3 前端：`frontend`

### 4.1 目录结构

```text
port-maintenance-web/
├─ package.json                          # 依赖（vue 3.5、vite 6、@vitejs/plugin-vue）与脚本（dev/build/preview）
├─ vite.config.js                        # Vite 配置：端口 5173、/api 代理、构建输出 dist/
├─ index.html                            # 页面入口 HTML
├─ .npmrc
├─ dist/                                 # 构建产物（index.html + assets/）
└─ src/
   ├─ main.js                            # Vue 应用挂载入口
   ├─ App.vue                            # 根组件：顶部栏 + 对话区 + 右侧面板 + Toast
   ├─ api.js                             # fetch 请求封装与统一错误处理
   ├─ styles.css                         # 全局样式
   ├─ utils\
   │  └─ format.js                       # 会话 ID、时间格式化、角色提示、快捷问题等工具
   ├─ composables\
   │  └─ useAgent.js                     # 全局组合式状态与业务动作
   └─ components\
      ├─ AppHeader.vue                   # 顶部导航、角色切换、健康状态、新建会话
      ├─ ChatPanel.vue                   # 对话输入区与消息列表
      ├─ MessageBubble.vue               # 单条消息气泡、意图/模式/耗时/降级提示
      ├─ SidePanel.vue                   # 右侧面板容器（四个标签页切换）
      ├─ EvidenceTab.vue                 # 引用证据列表
      ├─ DraftCard.vue                   # 工单草稿卡片与确认按钮
      ├─ TraceTab.vue                    # 工具调用步骤列表
      └─ OrdersTab.vue                   # 已确认工单列表与详情
```

### 4.2 前端各文件与组件职责

| 文件/组件 | 作用与说明 |
| --- | --- |
| `src/main.js` | 引入 `App.vue` 与 `styles.css`，创建并挂载 Vue 应用 |
| `src/App.vue` | 页面根布局：`AppHeader` + `main.workspace`（`ChatPanel` + `SidePanel`）+ 全局提示 Toast；调用 `useAgent().init()` 初始化健康状态、概览、工单与设备联想列表 |
| `src/api.js` | 封装 `fetch` 请求，统一处理 JSON/文本响应；HTTP 非 2xx 时抛出带 `status` 与 `detail` 的错误，供组合式函数展示提示 |
| `src/utils/format.js` | `newSessionId()` 生成会话 ID、`nowLabel()` 格式化时间、`ROLE_HINTS` 角色说明、`QUICK_PROMPTS` 快捷问题 |
| `src/composables/useAgent.js` | 前端状态中心：维护 `sessionId`、`role`（localStorage 持久化，默认点检员）、`health`、`overview`、`orders`、`deviceHints`、`messages`、`citations`、`drafts`、`traceSteps`、`traceId`、`activeTab`、`loading` 等响应式状态；动作包括 `init()`、`sendMessage()`、`confirmDraft()`、`loadOrders()`、`newConversation()`、`applyRole()`、`showTrace()`、`showDraft()`、`showToast()` |
| `AppHeader.vue` | 展示系统标题、后端健康/模式状态、角色切换（点检员/班组长/管理员）与“新对话”按钮 |
| `ChatPanel.vue` | 问题输入框、发送按钮、加载状态、快捷问题按钮；滚动展示消息列表 |
| `MessageBubble.vue` | 渲染用户/助手消息；展示意图、模式（LLM/规则降级）、耗时与降级原因，支持引用提示 |
| `SidePanel.vue` | 右侧信息面板容器，管理“引用证据 / 工单草稿 / 调用轨迹 / 工单记录”四个标签页 |
| `EvidenceTab.vue` | 按设备、标准、历史工单、备件、统计等类型渲染引用卡片及关键字段 |
| `DraftCard.vue` | 展示草稿的设备、部位、项目、内容、起修等级、维修等级、建议负责人、校验问题与状态；点检员角色禁用确认按钮；确认成功后显示 `WO-...` 工单号 |
| `TraceTab.vue` | 展示每轮问答的 `steps`（工具名、参数、结果摘要、成功状态、耗时）与 `trace_id` |
| `OrdersTab.vue` | 展示已确认工单列表及选中工单详情，支持刷新 |
| `styles.css` | 全局配色、布局、组件样式与响应式适配 |

### 4.3 前后端联调与构建

- 开发模式：`npm run dev` 启动 5173 端口，Vite 默认将 `/api` 代理到 `http://127.0.0.1:8080`（Java 版）；设置环境变量 `VITE_PROXY_TARGET=http://127.0.0.1:8000` 可切到 Python 版。
- 构建发布：`npm run build` 生成 `dist/`，将 `dist/*` 复制到：
  - Python 版：`python-backend\web\`
  - Java 版：`java-backend\src\main\resources\static\`
- 两套后端都直接以根路径提供 `index.html`，前端代码无需区分后端语言。

---

## 5. 数据库表与代码对应关系

| 数据表 | 业务含义 | Python 访问位置 | Java 访问位置 |
| --- | --- | --- | --- |
| `equipment` | 设备台账（270 条） | `models.Equipment`、`tools.py`、`validator.py` | `domain.Equipment`、`DataRepository`、`ToolRegistry`、`Validator` |
| `check_standard` | 检查标准库（611 条） | `models.CheckStandard`、`hybrid.py`、`tools.py`、`validator.py` | `domain.CheckStandard`、`StandardRetriever`、`DataRepository`、`Validator` |
| `maintenance_order` | 历史维修工单（2900 条） | `models.MaintenanceOrder`、`tools.py`、`validator.py` | `domain.MaintenanceOrder`、`DataRepository`、`ToolRegistry`、`Validator` |
| `work_hour` | 维修工时明细（4823 条） | `models.WorkHour`（当前仅入库与概览统计） | 表保留（当前问答链路未直接查询） |
| `spare_part` | 备件明细（2207 条） | `models.SparePart`、`tools.py`、`validator.py` | `domain.SparePart`、`DataRepository`、`ToolRegistry`、`Validator` |
| `staff` | 人员信息（1697 条） | `models.Staff`、`tools.py`、`validator.py` | `domain.Staff`、`DataRepository.findStaffByName`、`Validator` |
| `fault_stat` | 故障统计（45 条） | `models.FaultStat`、`tools.py` | `domain.FaultStat`、`DataRepository.allFaultStats`、`ToolRegistry` |
| `work_order` | 正式检修工单（初始 0） | `models.WorkOrder`、`work_order_service.py`、`routes.py` | `DataRepository.insertWorkOrder` 等、`WorkOrderService`、`ApiController` |
| `agent_trace` | Agent 调用轨迹（初始 0） | `models.AgentTrace`、`orchestrator._save_trace`、`routes.py` | `DataRepository.insertTrace / findTrace`、`Orchestrator`、`ApiController` |

---

## 6. 常见改动应该改哪里

| 需求 | Java 版位置 | Python 版位置 | 前端位置 |
| --- | --- | --- | --- |
| 新增或调整工具参数、工具实现 | `agent/ToolRegistry.java`（`specifications`、`call` 与 `toolXxx` 方法） | `agent/tools.py`（参数模型、`_tool_xxx`、`ToolRegistry`） | 无需改；结果由引用/草稿面板自动展示 |
| 调整规则降级回答与意图识别 | `agent/RulePlanner.java` | `agent/fallback.py` | 无需改 |
| 调整系统提示词/工具约束 | `agent/Orchestrator.java` 中 system prompt | `agent/prompts.py` | 无需改 |
| 调整归一化规则 | `normalize/Normalizer.java` | `app/normalize.py` | 无需改 |
| 调整同义词、检索权重、向量算法 | `retrieval/Synonyms.java`、`StandardRetriever.java`、`HashEmbedder.java` | `app/retrieval/synonyms.py`、`hybrid.py`、`embedder.py` | 无需改 |
| 新增或修改 REST 接口 | `api/ApiController.java`、`service/WorkOrderService.java` | `app/api/routes.py`、`app/schemas.py` | `src/api.js`、`src/composables/useAgent.js` 及对应组件 |
| 修改页面交互/样式 | 无需改后端 | 无需改后端 | `src/components/`、`src/App.vue`、`src/styles.css` |
| 数据库表结构变更 | `config`/`repo/DataRepository.java` 对应 SQL 与 RowMapper | `app/models.py`、`scripts/init_db.py`、`scripts/etl.py` | 视接口字段调整 |
| 标准库更新后重建检索数据 | 调 `StandardRetriever.refresh()` 或重启服务（首次检索懒加载重建） | 运行 `python -m scripts.build_index` 重建 npz，重启服务 | 无需改 |
| 修改端口/数据库/Redis/LLM 配置 | `src/main/resources/application.yml` 或环境变量 | `.env` / 环境变量 | 开发代理改 `VITE_PROXY_TARGET` |

---

## 7. 启动与验证命令速查

### Java 版

```powershell
Set-Location 'java-backend'
# 一键启动（双击 start.bat 等价）
powershell -ExecutionPolicy Bypass -File 'scripts\start.ps1'
# 手动离线打包并运行
mvn -B -o -DskipTests package
java '-Dfile.encoding=UTF-8' -jar 'target\port-maintenance-agent-java.jar'
# 运行 12 条 JUnit 测试
mvn -B -o test
```

### Python 版

```powershell
Set-Location 'python-backend'
# 一键启动（双击 start.bat 等价）
powershell -ExecutionPolicy Bypass -File 'scripts\start.ps1'
# 手动启动
.\.venv\Scripts\python.exe -m scripts.run_dev
# 初始化数据库 / 导入数据 / 重建标准向量索引（首次部署顺序执行）
.\.venv\Scripts\python.exe -m scripts.init_db
.\.venv\Scripts\python.exe -m scripts.etl
.\.venv\Scripts\python.exe -m scripts.build_index
# 运行 21 条 pytest 测试
.\.venv\Scripts\python.exe -m pytest tests -q
```

### 前端

```powershell
Set-Location 'frontend'
npm run dev        # 开发模式，默认代理到 8080（Java 版）
npm run build      # 生成 dist/，复制到两套后端静态目录后重启对应后端
```

访问地址：Java 版 `http://127.0.0.1:8080/`，Python 版 `http://127.0.0.1:8000/`，两者健康检查分别为 `/api/health`。