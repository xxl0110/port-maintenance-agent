package com.porthub.maintenance.api;

import com.porthub.maintenance.agent.Orchestrator;
import com.porthub.maintenance.cache.CacheService;
import com.porthub.maintenance.common.ApiException;
import com.porthub.maintenance.domain.Equipment;
import com.porthub.maintenance.repo.DataRepository;
import com.porthub.maintenance.service.WorkOrderService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REST API：与 Python FastAPI 版保持完全一致的路径与返回结构，Vue 3 前端可无缝切换两套后端。 */
@RestController
@RequestMapping("/api")
public class ApiController {
    private final Orchestrator orchestrator;
    private final WorkOrderService workOrderService;
    private final CacheService cache;
    private final DataRepository repo;

    public ApiController(Orchestrator orchestrator, WorkOrderService workOrderService, CacheService cache, DataRepository repo) {
        this.orchestrator = orchestrator;
        this.workOrderService = workOrderService;
        this.cache = cache;
        this.repo = repo;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return orchestrator.health();
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return orchestrator.overview();
    }

    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        String message = req.get("message") == null ? "" : String.valueOf(req.get("message")).strip();
        if (message.isEmpty()) throw new ApiException(422, "消息内容不能为空");
        if (message.length() > 2000) throw new ApiException(422, "消息内容不能超过 2000 字");
        String sessionId = str(req.get("session_id"));
        String deviceHint = str(req.get("device_hint"));
        String role = str(req.get("role"));
        return orchestrator.handle(message, sessionId, deviceHint, role == null || role.isBlank() ? "点检员" : role);
    }

    @PostMapping("/work-orders/confirm")
    public Map<String, Object> confirmWorkOrder(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        String draftId = str(req.get("draft_id"));
        if (draftId == null || draftId.isBlank()) throw new ApiException(422, "draft_id: 不能为空");
        String confirmedBy = str(req.get("confirmed_by"));
        String role = str(req.get("role"));
        return workOrderService.confirm(draftId.trim(),
                confirmedBy == null || confirmedBy.isBlank() ? "班组长" : confirmedBy,
                role == null || role.isBlank() ? "班组长" : role);
    }

    @GetMapping("/work-orders")
    public List<Map<String, Object>> listWorkOrders(@RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "50") int limit,
                                                    @RequestParam(defaultValue = "0") int offset) {
        if (limit < 1 || limit > 200) throw new ApiException(422, "limit 必须在 1~200 之间");
        if (offset < 0) throw new ApiException(422, "offset 不能小于 0");
        return workOrderService.list(status, limit, offset);
    }

    @GetMapping("/work-orders/{orderId}")
    public Map<String, Object> getWorkOrder(@PathVariable long orderId) {
        return workOrderService.get(orderId);
    }

    @GetMapping("/drafts/{draftId}")
    public Map<String, Object> getDraft(@PathVariable String draftId) {
        return workOrderService.loadDraft(draftId);
    }

    @GetMapping("/traces/{traceId}")
    public Map<String, Object> getTrace(@PathVariable String traceId) {
        Map<String, Object> trace = orchestrator.getTrace(traceId);
        if (trace == null) throw new ApiException(404, "轨迹不存在");
        return trace;
    }

    @GetMapping("/sessions/{sessionId}/history")
    public Map<String, Object> getHistory(@PathVariable String sessionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session_id", sessionId);
        out.put("messages", cache.getHistory(sessionId));
        return out;
    }

    @DeleteMapping("/sessions/{sessionId}")
    public Map<String, Object> clearSession(@PathVariable String sessionId) {
        cache.clearHistory(sessionId);
        return Map.of("ok", true);
    }

    @GetMapping("/devices/search")
    public List<Map<String, Object>> searchDevices(@RequestParam(defaultValue = "") String q,
                                                   @RequestParam(defaultValue = "10") int limit) {
        if (limit < 1 || limit > 50) throw new ApiException(422, "limit 必须在 1~50 之间");
        String query = q == null ? "" : q.strip();
        if (query.length() > 64) query = query.substring(0, 64);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Equipment e : repo.searchEquipment(query, limit)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", e.name());
            item.put("code", e.code());
            item.put("type_norm", e.typeNorm());
            item.put("status_text", "1".equals(e.status()) ? "在用" : "停用");
            out.add(item);
        }
        return out;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}