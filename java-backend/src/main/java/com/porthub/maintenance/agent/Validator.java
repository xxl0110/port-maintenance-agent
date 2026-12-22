package com.porthub.maintenance.agent;

import com.porthub.maintenance.domain.Equipment;
import com.porthub.maintenance.normalize.Normalizer;
import com.porthub.maintenance.repo.DataRepository;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 结果校验与幻觉拦截：位号存在性、引用可回溯、工单草稿字段可核实。 */
@Component
public class Validator {
    private static final Pattern CODE_RE = Pattern.compile(
            "\\b(?:(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH|DL)\\d+(?:-\\d+)?|HH00-[A-Z0-9]+(?:-[A-Z0-9]+)+)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter ISO_SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final DataRepository repo;

    public Validator(DataRepository repo) {
        this.repo = repo;
    }

    // ------------------------------------------------------------ 回答文本
    public List<String> findUnknownDeviceCodes(String answer) {
        Set<String> tokens = new HashSet<>();
        Matcher m = CODE_RE.matcher(answer == null ? "" : answer);
        while (m.find()) tokens.add(m.group().toUpperCase());
        if (tokens.isEmpty()) return List.of();
        Set<String> known = new HashSet<>();
        for (String n : repo.equipmentNames()) if (n != null) known.add(n.toUpperCase());
        for (String c : repo.equipmentCodes()) if (c != null) known.add(c.toUpperCase());
        Set<String> unknown = new TreeSet<>();
        for (String t : tokens) if (!known.contains(t)) unknown.add(t);
        return new ArrayList<>(unknown);
    }

    // ------------------------------------------------------------ 引用
    public record CitationValidation(List<Map<String, Object>> clean, List<String> issues) {
    }

    public CitationValidation validateCitations(List<Map<String, Object>> citations) {
        List<String> issues = new ArrayList<>();
        List<Map<String, Object>> clean = new ArrayList<>();
        if (citations == null) return new CitationValidation(clean, issues);
        for (Map<String, Object> c : citations) {
            String type = c.get("type") == null ? null : String.valueOf(c.get("type"));
            Object cid = c.get("id");
            boolean ok = true;
            if ("standard".equals(type)) {
                try {
                    ok = repo.standardSeqExists(Integer.parseInt(String.valueOf(cid)));
                } catch (NumberFormatException e) {
                    ok = false;
                }
            } else if ("device".equals(type)) {
                String id = String.valueOf(cid);
                ok = !repo.equipmentByName(id).isEmpty() || !repo.equipmentByCode(id).isEmpty();
            } else if ("order".equals(type)) {
                String id = cid == null ? "" : String.valueOf(cid);
                int at = id.indexOf('@');
                ok = at > 0 && at < id.length() - 1 && repo.orderExistsOnDate(id.substring(0, at), id.substring(at + 1));
            } else if ("spare".equals(type)) {
                ok = cid != null && repo.materialCodeExists(String.valueOf(cid));
            }
            if (ok) clean.add(c);
            else issues.add("引用校验失败：" + type + "#" + cid + " 在库中不存在");
        }
        return new CitationValidation(clean, issues);
    }

    // ------------------------------------------------------------ 工单草稿
    public List<String> validateDraft(Map<String, Object> draft) {
        List<String> issues = new ArrayList<>();
        if (draft == null) {
            issues.add("工单草稿为空");
            return issues;
        }
        String deviceName = str(draft.get("device_name"));
        Optional<Equipment> devOpt = repo.findEquipmentByName(deviceName == null ? "" : deviceName);
        if (devOpt.isEmpty()) {
            issues.add("设备「" + deviceName + "」不在设备台账中");
        } else {
            Object code = draft.get("device_code");
            if (code != null && !String.valueOf(code).isEmpty() && !String.valueOf(code).equals(devOpt.get().code())) {
                issues.add("设备位号与台账不一致");
            }
        }
        if (!Normalizer.LEVELS.contains(str(draft.get("repair_level")))) {
            issues.add("起修等级非法：" + draft.get("repair_level"));
        }
        if (!Normalizer.LEVELS.contains(str(draft.get("maintenance_level")))) {
            issues.add("维修等级非法：" + draft.get("maintenance_level"));
        }
        String owner = str(draft.get("suggested_owner"));
        if (owner != null && !owner.isEmpty()) {
            boolean inStaff = repo.findStaffByName(owner).isPresent();
            boolean inHistory = repo.ownerExistsInOrders(owner);
            if (!inStaff && !inHistory) issues.add("负责人「" + owner + "」不在人员库或历史工单中");
        }
        if (isBlank(draft.get("part_name"))) issues.add("缺少部位名称");
        if (isBlank(draft.get("project_name"))) issues.add("缺少检修项目名称");
        return issues;
    }

    public static String nowIso() {
        return LocalDateTime.now().format(ISO_SECONDS);
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static boolean isBlank(Object v) {
        return v == null || String.valueOf(v).isEmpty();
    }
}