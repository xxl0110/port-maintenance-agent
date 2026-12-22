package com.porthub.maintenance.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.porthub.maintenance.cache.CacheService;
import com.porthub.maintenance.config.AppProperties;
import com.porthub.maintenance.repo.DataRepository;
import com.porthub.maintenance.retrieval.HashEmbedder;
import com.porthub.maintenance.retrieval.StandardRetriever;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.output.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Agent 核心编排：意图路由 + 工具调用（LangChain4j Function Calling / 本地规则降级）+ 校验 + 轨迹落库。 */
@Service
public class Orchestrator {
    private static final Logger log = LoggerFactory.getLogger(Orchestrator.class);
    private static final DateTimeFormatter DRAFT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Map<String, String> MATCH_LABELS = Map.of(
            "hybrid", "关键词+语义", "keyword", "关键词", "semantic", "语义召回");

    private static final String SYSTEM_PROMPT = """
            你是「港口设备检修智能体」，服务于黄骅港国家能源集团设备管理平台的检修业务，覆盖装船机、翻车机、皮带机、取料机、堆料机、卸料小车等港口设备。

            你必须遵守以下规则：
            1. 只能依据工具返回的真实数据回答，禁止编造设备位号、设备参数、标准条款、历史工单、负责人姓名、故障数字。工具返回空或失败时如实说明。
            2. 涉及具体设备的检修问题，严格按以下顺序调用工具：queryDevice → searchStandard → findSimilarOrders → draftWorkOrder，工具调用总步数不超过 4 步。
            3. 回答任何设备问题前先调用 queryDevice。如果 found=false 或 ambiguous=true，必须停下来向用户澄清设备位号，不得继续猜测。
            4. searchStandard 的 keyword 传现场故障现象（如“堵料开关”），equipment_type 传设备归一机种，major 传“电气”或“机械”。若 keyword_direct_hits=0，必须在回答中明确写“关键词直接命中 0 条，经同义扩展与语义召回命中”，并写出命中的标准序号。
            5. draftWorkOrder 只生成工单草稿，绝不代表已提交。回答中必须提示“工单为草稿，需班组长确认后才会写入工单库”。是否停机由现场按安全规程判断，不作绝对化指令。
            6. 引用标准写“第N条《检查部位》”，引用历史工单写“日期 + 项目 + 负责人”。
            7. 回答使用简体中文，结构固定为：
            【结论】一句话给出结论（设备机种、等级、建议负责人等）。
            【判定依据】分 1/2/3 列出设备台账、检查标准、历史工单依据。
            【建议】给出下一步操作建议与人工确认提醒。
            8. 与设备检修无关的问题，礼貌说明你的职责范围并引导用户回到设备检修场景。""";

    private final AppProperties props;
    private final DataRepository repo;
    private final ToolRegistry registry;
    private final RulePlanner planner;
    private final Validator validator;
    private final CacheService cache;
    private final StandardRetriever retriever;
    private final ObjectMapper mapper;
    private final ChatLanguageModel llm;

    public Orchestrator(AppProperties props, DataRepository repo, ToolRegistry registry, RulePlanner planner,
                        Validator validator, CacheService cache, StandardRetriever retriever, ObjectMapper mapper) {
        this.props = props;
        this.repo = repo;
        this.registry = registry;
        this.planner = planner;
        this.validator = validator;
        this.cache = cache;
        this.retriever = retriever;
        this.mapper = mapper;
        String apiKey = props.getLlm().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            this.llm = OpenAiChatModel.builder()
                    .baseUrl(props.getLlm().getBaseUrl())
                    .apiKey(apiKey.trim())
                    .modelName(props.getLlm().getModel())
                    .temperature(props.getLlm().getTemperature())
                    .timeout(Duration.ofSeconds(Math.max(1, (long) props.getLlm().getTimeoutSeconds())))
                    .maxRetries(1)
                    .build();
            log.info("LangChain4j LLM 模式已启用：model={}", props.getLlm().getModel());
        } else {
            this.llm = null;
            log.info("未配置 LLM_API_KEY，使用本地规则降级模式");
        }
    }

    public boolean llmEnabled() {
        return llm != null;
    }

    public String llmModel() {
        return llm == null ? null : props.getLlm().getModel();
    }

    // ================================================================== 运行态（工具步骤、引用、证据收集）
    private class RunState {
        final List<Map<String, Object>> steps = new ArrayList<>();
        final List<Map<String, Object>> citations = new ArrayList<>();
        final Set<String> citationKeys = new HashSet<>();
        Map<String, Object> draft;
        final List<Map<String, Object>> devices = new ArrayList<>();
        final List<Map<String, Object>> standards = new ArrayList<>();
        final List<Map<String, Object>> orders = new ArrayList<>();
        final List<Map<String, Object>> spares = new ArrayList<>();
        Map<String, Object> stat;

        void reset() {
            steps.clear();
            citations.clear();
            citationKeys.clear();
            draft = null;
            devices.clear();
            standards.clear();
            orders.clear();
            spares.clear();
            stat = null;
        }

        void addCitation(Map<String, Object> c) {
            String key = c.get("type") + "#" + c.get("id");
            if (citationKeys.add(key)) citations.add(c);
        }

        ToolResult runTool(String name, Map<String, Object> args) {
            int maxSteps = props.getAgent().getMaxSteps();
            if (steps.size() >= maxSteps) {
                return ToolResult.fail("超出最大步数", "已达到最大工具调用步数（" + maxSteps + " 步）");
            }
            long st = System.nanoTime();
            ToolResult res = registry.call(name, args);
            double elapsed = Math.round((System.nanoTime() - st) / 1_000_000.0 * 10) / 10.0;
            Map<String, Object> step = map(
                    "step", steps.size() + 1,
                    "tool", name,
                    "args", args,
                    "ok", res.ok(),
                    "summary", res.ok() ? res.summary() : (res.error() != null ? res.error() : res.summary()),
                    "elapsed_ms", elapsed
            );
            steps.add(step);
            if (res.ok()) collect(name, res.data());
            return res;
        }

        private void collect(String name, Map<String, Object> data) {
            switch (name) {
                case "queryDevice" -> {
                    if (!Boolean.TRUE.equals(data.get("found"))) return;
                    List<Map<String, Object>> items = asList(data.get("items"));
                    for (int i = 0; i < Math.min(2, items.size()); i++) {
                        Map<String, Object> it = items.get(i);
                        devices.add(it);
                        addCitation(map(
                                "type", "device",
                                "id", it.get("name"),
                                "title", it.get("name") + " · " + it.get("type_norm"),
                                "detail", it.get("code") + " · " + it.get("status_text") + " · " + orDash(it.get("manufacturer")),
                                "source", "01_设备台账"));
                    }
                }
                case "searchStandard" -> {
                    standards.add(data);
                    List<Map<String, Object>> items = asList(data.get("items"));
                    for (int i = 0; i < Math.min(3, items.size()); i++) {
                        Map<String, Object> it = items.get(i);
                        String match = String.valueOf(it.get("match"));
                        addCitation(map(
                                "type", "standard",
                                "id", it.get("seq"),
                                "title", "标准第" + it.get("seq") + "条 · " + it.get("inspect_part"),
                                "detail", it.get("equipment_type") + "/" + it.get("equipment_name") + " · " + it.get("inspect_major")
                                        + " · 周期" + it.get("cycle") + " · " + MATCH_LABELS.getOrDefault(match, match),
                                "source", "19_设备检查项目标准库"));
                    }
                }
                case "findSimilarOrders" -> {
                    orders.add(data);
                    List<Map<String, Object>> items = asList(data.get("items"));
                    for (int i = 0; i < Math.min(3, items.size()); i++) {
                        Map<String, Object> o = items.get(i);
                        String oid = o.get("device_name") + "@" + o.get("start_time");
                        String project = o.get("project_name") == null ? "" : String.valueOf(o.get("project_name"));
                        addCitation(map(
                                "type", "order",
                                "id", oid,
                                "title", o.get("start_time") + " " + prefix(project, 40),
                                "detail", "部位 " + orDash(o.get("part_name")) + " · 负责人 " + orDash(o.get("owner_name"))
                                        + " · 起修" + orDash(o.get("repair_level")) + "/维修" + orDash(o.get("maintenance_level")),
                                "source", "14_穿插计划"));
                    }
                }
                case "draftWorkOrder" -> draft = asMap(data.get("draft"));
                case "querySpare" -> {
                    spares.add(data);
                    List<Map<String, Object>> items = asList(data.get("items"));
                    for (int i = 0; i < Math.min(3, items.size()); i++) {
                        Map<String, Object> it = items.get(i);
                        addCitation(map(
                                "type", "spare",
                                "id", it.get("material_code"),
                                "title", it.get("material_code") + " · " + prefix(String.valueOf(it.get("material_name")), 40),
                                "detail", it.get("internal_price") + " 元/" + it.get("unit_norm") + " · 单位归一自 " + it.get("unit_raw"),
                                "source", "15_备件"));
                    }
                }
                case "statFault" -> {
                    stat = data;
                    List<String> months = new ArrayList<>();
                    Object rawMonths = data.get("months");
                    if (rawMonths instanceof List<?> ms) {
                        for (Object m : ms) months.add(String.valueOf(m));
                    }
                    addCitation(map(
                            "type", "stat",
                            "id", "04",
                            "title", "设备故障统计",
                            "detail", (months.isEmpty() ? "最早" : months.get(0)) + " 至 " + (months.isEmpty() ? "最新" : months.get(months.size() - 1))
                                    + " · 共 " + data.get("total_count") + " 次 / " + data.get("total_hours") + " 小时",
                            "source", "04_设备故障"));
                }
                default -> {
                }
            }
        }
    }

    // ================================================================== 主入口
    public Map<String, Object> handle(String message, String sessionId, String deviceHint, String role) {
        long t0 = System.nanoTime();
        String msg = message == null ? "" : message.strip();
        String sid = (sessionId == null || sessionId.isBlank()) ? uuidHex() : sessionId;
        String traceId = uuidHex();
        String safeRole = (role == null || role.isBlank()) ? "点检员" : role;
        String hint = deviceHint == null || deviceHint.isBlank() ? null : deviceHint.strip();

        List<Map<String, String>> history = cache.getHistory(sid);
        RunState state = new RunState();
        String mode = llm != null ? "llm" : "fallback";
        String degradationReason = null;
        String answer = "";
        String intent = "clarify";
        String status = "ok";
        Map<String, Object> planDraft = null;
        List<String> validationIssues = new ArrayList<>();

        // 1) 大模型模式（失败自动降级）
        if (llm != null) {
            try {
                LlmResult lr = runLlm(msg, hint, safeRole, history, state);
                answer = lr.answer;
                intent = lr.intent;
                status = lr.status;
                List<String> unknown = unknownCodes(answer, msg);
                if (!unknown.isEmpty()) {
                    throw new IllegalStateException("校验器拦截：回答包含库中不存在的设备位号 " + String.join("、", unknown));
                }
            } catch (Exception e) {
                log.warn("LLM 模式失败，切换本地规则降级模式：{}", e.getMessage());
                degradationReason = "大模型调用或校验失败（" + e.getMessage() + "），已切换本地规则模式";
                mode = "fallback";
                state.reset();
                answer = "";
            }
        }

        // 2) 本地规则降级模式
        if ("fallback".equals(mode)) {
            RulePlanner.PlanResult plan = planner.run(msg, hint, state::runTool);
            answer = plan.answer();
            intent = plan.intent();
            status = plan.status();
            planDraft = plan.draft();
            List<String> unknown = unknownCodes(answer, msg);
            if (!unknown.isEmpty()) validationIssues.add("回答包含未识别设备位号：" + String.join("、", unknown));
        }

        // 3) 引用校验
        Validator.CitationValidation cv = validator.validateCitations(state.citations);
        validationIssues.addAll(cv.issues());

        // 4) 工单草稿入库校验 + 暂存
        Map<String, Object> draft = state.draft != null ? state.draft : planDraft;
        Map<String, Object> draftPayload = null;
        if (draft != null) {
            List<String> draftIssues = validator.validateDraft(draft);
            if (!draftIssues.isEmpty()) {
                validationIssues.addAll(draftIssues);
            } else {
                String draftId = "D" + uuidHex().substring(0, 10).toUpperCase();
                draftPayload = new LinkedHashMap<>(draft);
                draftPayload.put("draft_id", draftId);
                draftPayload.put("status", "DRAFT");
                draftPayload.put("session_id", sid);
                draftPayload.put("trace_id", traceId);
                draftPayload.put("created_by", safeRole);
                draftPayload.put("created_at", LocalDateTime.now().format(DRAFT_TIME));
                cache.saveDraft(draftId, draftPayload);
                if (answer.contains("{draft_no}")) {
                    answer = answer.replace("{draft_no}", draftId);
                } else if (!answer.contains(draftId)) {
                    answer = answer.stripTrailing() + "\n\n【工单草稿】草稿号 " + draftId + "（尚未落库，需班组长确认后才会写入工单库）。";
                }
            }
        }
        int elapsedMs = (int) ((System.nanoTime() - t0) / 1_000_000);

        // 5) 调用轨迹落库
        saveTrace(traceId, sid, msg, intent, answer, cv.clean(), state.steps, draftPayload, mode, status, elapsedMs);

        // 6) 会话记忆
        try {
            cache.appendHistory(sid, msg, answer);
        } catch (Exception e) {
            log.warn("写入会话记忆失败：{}", e.getMessage());
        }

        Map<String, Object> validation = map("passed", validationIssues.isEmpty(), "issues", validationIssues);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("session_id", sid);
        resp.put("trace_id", traceId);
        resp.put("answer", answer);
        resp.put("intent", intent);
        resp.put("mode", mode);
        resp.put("status", status);
        resp.put("citations", cv.clean());
        resp.put("steps", state.steps);
        resp.put("draft", draftPayload);
        resp.put("elapsed_ms", elapsedMs);
        resp.put("degradation_reason", degradationReason);
        resp.put("validation", validation);
        return resp;
    }

    // ================================================================== LangChain4j Function Calling 循环
    private record LlmResult(String answer, String intent, String status) {
    }

    private LlmResult runLlm(String message, String deviceHint, String role, List<Map<String, String>> history, RunState state) {
        String system = SYSTEM_PROMPT + "\n当前用户角色：" + role + "。";
        String userContent = message;
        if (deviceHint != null) userContent += "\n（系统带入上下文：设备位号 " + deviceHint + "）";

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(system));
        int maxHistory = props.getAgent().getHistoryTurns() * 2;
        int start = Math.max(0, history.size() - maxHistory);
        for (int i = start; i < history.size(); i++) {
            Map<String, String> turn = history.get(i);
            String content = turn.get("content") == null ? "" : turn.get("content");
            if ("assistant".equals(turn.get("role"))) messages.add(AiMessage.from(content));
            else messages.add(UserMessage.from(content));
        }
        messages.add(UserMessage.from(userContent));

        List<ToolSpecification> tools = registry.specifications();
        List<String> usedTools = new ArrayList<>();
        String finalContent = null;
        int maxSteps = props.getAgent().getMaxSteps();

        for (int step = 0; step <= maxSteps; step++) {
            Response<AiMessage> resp = llm.generate(messages, tools);
            AiMessage ai = resp.content();
            List<ToolExecutionRequest> requests = ai == null ? null : ai.toolExecutionRequests();
            if (requests == null || requests.isEmpty()) {
                finalContent = ai == null || ai.text() == null ? "" : ai.text().strip();
                break;
            }
            messages.add(ai);
            for (ToolExecutionRequest req : requests) {
                String argsText = req.arguments() == null || req.arguments().isBlank() ? "{}" : req.arguments();
                ToolResult result;
                try {
                    Map<String, Object> args = mapper.readValue(argsText, new TypeReference<LinkedHashMap<String, Object>>() {});
                    result = state.runTool(req.name(), args);
                    usedTools.add(req.name());
                } catch (Exception e) {
                    result = ToolResult.fail("参数解析失败", "工具参数不是合法 JSON");
                }
                messages.add(ToolExecutionResultMessage.from(req, toolResultJson(result)));
            }
            if (usedTools.size() >= maxSteps) break;
        }
        if (finalContent == null || finalContent.isBlank()) {
            throw new IllegalStateException("模型在最大步数内未给出最终回答");
        }
        return new LlmResult(finalContent, inferIntent(usedTools), usedTools.isEmpty() ? "clarify" : "ok");
    }

    private String toolResultJson(ToolResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", result.ok());
        payload.put("data", result.ok() ? result.data() : null);
        payload.put("error", result.error());
        try {
            return mapper.writeValueAsString(payload);
        } catch (Exception e) {
            return "{\"ok\":false,\"data\":null,\"error\":\"工具结果序列化失败\"}";
        }
    }

    private static String inferIntent(List<String> usedTools) {
        if (usedTools.contains("draftWorkOrder")) return "work_order_draft";
        if (usedTools.contains("statFault")) return "fault_analysis";
        if (usedTools.contains("querySpare")) return "spare_query";
        if (usedTools.contains("searchStandard")) return "standard_search";
        if (usedTools.contains("queryDevice")) return "device_query";
        return "clarify";
    }

    private List<String> unknownCodes(String text, String message) {
        String upperMsg = message == null ? "" : message.toUpperCase();
        List<String> out = new ArrayList<>();
        for (String c : validator.findUnknownDeviceCodes(text)) {
            if (!upperMsg.contains(c)) out.add(c);
        }
        return out;
    }

    // ================================================================== 轨迹落库 / 查询
    private void saveTrace(String traceId, String sessionId, String question, String intent, String answer,
                           List<Map<String, Object>> citations, List<Map<String, Object>> steps,
                           Map<String, Object> draft, String mode, String status, int elapsedMs) {
        try {
            repo.insertTrace(traceId, sessionId, question, intent, answer,
                    mapper.writeValueAsString(citations), mapper.writeValueAsString(steps),
                    draft == null ? null : mapper.writeValueAsString(draft), mode, status, elapsedMs);
        } catch (Exception e) {
            log.warn("调用轨迹落库失败：{}", e.getMessage());
        }
    }

    public Map<String, Object> getTrace(String traceId) {
        Optional<Map<String, Object>> t = repo.findTrace(traceId);
        if (t.isEmpty()) return null;
        Map<String, Object> m = t.get();
        if (m.get("citations") == null) m.put("citations", new ArrayList<>());
        if (m.get("steps") == null) m.put("steps", new ArrayList<>());
        return m;
    }

    // ================================================================== 健康检查 / 概览
    public Map<String, Object> health() {
        boolean dbOk = true;
        String dbError = null;
        try {
            repo.testConnection();
        } catch (Exception e) {
            dbOk = false;
            dbError = e.getMessage();
        }
        int indexSize = 0;
        try {
            indexSize = retriever.indexSize();
        } catch (Exception e) {
            log.warn("向量索引加载失败：{}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", dbOk ? "ok" : "degraded");
        out.put("mysql", dbOk);
        out.put("mysql_error", dbError);
        out.put("cache_backend", cache.backend());
        out.put("cache_ok", cache.ping());
        out.put("llm_enabled", llm != null);
        out.put("llm_model", llm != null ? props.getLlm().getModel() : null);
        out.put("embedding_backend", HashEmbedder.NAME);
        out.put("vector_index_size", indexSize);
        out.put("max_steps", props.getAgent().getMaxSteps());
        return out;
    }

    public Map<String, Object> overview() {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("equipment", repo.tableCount("equipment"));
        counts.put("check_standard", repo.tableCount("check_standard"));
        counts.put("maintenance_order", repo.tableCount("maintenance_order"));
        counts.put("work_hour", repo.tableCount("work_hour"));
        counts.put("spare_part", repo.tableCount("spare_part"));
        counts.put("staff", repo.tableCount("staff"));
        counts.put("fault_stat", repo.tableCount("fault_stat"));
        counts.put("work_order", repo.tableCount("work_order"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("counts", counts);
        out.put("mode", llm != null ? "llm" : "fallback");
        out.put("cache_backend", cache.backend());
        out.put("vector_index_size", retriever.indexSize());
        return out;
    }

    // ================================================================== 小工具
    private static String uuidHex() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String orDash(Object v) {
        if (v == null) return "—";
        String s = String.valueOf(v);
        return s.isEmpty() ? "—" : s;
    }

    private static String prefix(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asList(Object v) {
        return v instanceof List<?> ? (List<Map<String, Object>>) v : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
    }
}