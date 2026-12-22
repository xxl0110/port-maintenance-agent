package com.porthub.maintenance.service;

import com.porthub.maintenance.agent.Validator;
import com.porthub.maintenance.cache.CacheService;
import com.porthub.maintenance.common.ApiException;
import com.porthub.maintenance.repo.DataRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 工单业务服务：Agent 只生成草稿，落库必须经班组长 / 管理员确认。 */
@Service
public class WorkOrderService {
    public static final Set<String> ALLOWED_CONFIRM_ROLES = Set.of("班组长", "管理员", "admin");
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final DataRepository repo;
    private final CacheService cache;
    private final Validator validator;

    public WorkOrderService(DataRepository repo, CacheService cache, Validator validator) {
        this.repo = repo;
        this.cache = cache;
        this.validator = validator;
    }

    private static String generateOrderNo() {
        return "WO-" + LocalDate.now().format(YMD) + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase();
    }

    public synchronized Map<String, Object> confirm(String draftId, String confirmedBy, String role) {
        if (role == null || !ALLOWED_CONFIRM_ROLES.contains(role)) {
            throw new ApiException(403, "仅班组长或管理员可确认提交工单，点检员只能查看草稿");
        }
        Map<String, Object> draft = cache.loadDraft(draftId);
        if (draft == null) throw new ApiException(404, "工单草稿不存在或已过期，请重新发起对话生成");

        // 幂等：同一草稿重复确认直接返回已生成工单
        if ("CONFIRMED".equals(draft.get("status")) && draft.get("order_no") != null && !String.valueOf(draft.get("order_no")).isBlank()) {
            var existing = repo.findWorkOrderByOrderNo(String.valueOf(draft.get("order_no")));
            if (existing.isPresent()) return existing.get();
        }

        List<String> issues = validator.validateDraft(draft);
        if (!issues.isEmpty()) throw new ApiException(422, "草稿校验未通过：" + String.join("；", issues));

        String orderNo = generateOrderNo();
        for (int i = 0; i < 5 && repo.orderNoExists(orderNo); i++) orderNo = generateOrderNo();

        String createdBy = draft.get("created_by") == null || String.valueOf(draft.get("created_by")).isBlank()
                ? "点检员" : String.valueOf(draft.get("created_by"));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("order_no", orderNo);
        fields.put("device_name", draft.get("device_name"));
        fields.put("device_code", draft.get("device_code"));
        fields.put("part_name", draft.get("part_name"));
        fields.put("project_name", draft.get("project_name"));
        fields.put("content", draft.get("content"));
        fields.put("repair_level", draft.get("repair_level"));
        fields.put("maintenance_level", draft.get("maintenance_level"));
        fields.put("suggested_owner", draft.get("suggested_owner"));
        fields.put("owner_no", draft.get("owner_no"));
        fields.put("status", "CONFIRMED");
        fields.put("source", "AGENT");
        fields.put("session_id", draft.get("session_id"));
        fields.put("trace_id", draft.get("trace_id"));
        fields.put("created_by", createdBy);
        fields.put("confirmed_by", confirmedBy);

        long id = repo.insertWorkOrder(fields);
        Map<String, Object> saved = repo.findWorkOrderById(id)
                .orElseThrow(() -> new ApiException(500, "工单落库后读取失败"));

        draft.put("status", "CONFIRMED");
        draft.put("order_no", orderNo);
        draft.put("confirmed_by", confirmedBy);
        draft.put("confirmed_at", Validator.nowIso());
        cache.saveDraft(draftId, draft);
        return saved;
    }

    public Map<String, Object> get(long orderId) {
        return repo.findWorkOrderById(orderId).orElseThrow(() -> new ApiException(404, "工单不存在"));
    }

    public List<Map<String, Object>> list(String status, int limit, int offset) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int safeOffset = Math.max(offset, 0);
        String st = status == null || status.isBlank() ? null : status.trim();
        return repo.listWorkOrders(st, safeLimit, safeOffset);
    }

    public Map<String, Object> loadDraft(String draftId) {
        Map<String, Object> draft = cache.loadDraft(draftId);
        if (draft == null) throw new ApiException(404, "草稿不存在或已过期");
        return draft;
    }
}