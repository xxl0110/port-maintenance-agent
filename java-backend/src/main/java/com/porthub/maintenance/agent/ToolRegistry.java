package com.porthub.maintenance.agent;

import com.porthub.maintenance.domain.CheckStandard;
import com.porthub.maintenance.domain.Equipment;
import com.porthub.maintenance.domain.FaultStat;
import com.porthub.maintenance.domain.MaintenanceOrder;
import com.porthub.maintenance.domain.SparePart;
import com.porthub.maintenance.domain.Staff;
import com.porthub.maintenance.normalize.Normalizer;
import com.porthub.maintenance.repo.DataRepository;
import com.porthub.maintenance.retrieval.StandardRetriever;
import com.porthub.maintenance.retrieval.Synonyms;
import dev.langchain4j.agent.tool.JsonSchemaProperty;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 6 个业务工具：Agent 唯一的取数通道，所有设备 / 标准 / 工单 / 备件数据均来自数据库。 */
@Service
public class ToolRegistry {
    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    private static final Pattern MAIN_DEVICE_RE = Pattern.compile("^(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH|DL)\\d+(?:-\\d+)?$");
    private static final Pattern MONTH_FULL_RE = Pattern.compile("^(\\d{4})[-/.年]?(\\d{1,2})月?$");
    private static final Pattern MONTH_SHORT_RE = Pattern.compile("^(\\d{1,2})月?$");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String UNIT_NOTE = "计量单位已按标准归一（EA/PC/个/只→件，KG/千克→千克，TO/吨→吨，L/升→升，M/米→米），价格为单位内部附加价";

    private final DataRepository repo;
    private final StandardRetriever retriever;

    public ToolRegistry(DataRepository repo, StandardRetriever retriever) {
        this.repo = repo;
        this.retriever = retriever;
    }

    // ================================================================== 工具描述（LangChain4j Function Calling）
    public List<ToolSpecification> specifications() {
        List<ToolSpecification> specs = new ArrayList<>();
        specs.add(ToolSpecification.builder()
                .name("queryDevice")
                .description("按设备位号或名称查询设备台账，返回设备位号、归一机种、在用状态、厂家、投用日期。回答任何设备问题前必须先调用。")
                .addParameter("query", JsonSchemaProperty.STRING)
                .build());
        specs.add(ToolSpecification.builder()
                .name("searchStandard")
                .description("检索设备检查项目标准库（611 条），混合关键词与语义召回。入参 keyword 必填，equipment_type/major 可选。")
                .addParameter("keyword", JsonSchemaProperty.STRING)
                .addOptionalParameter("equipment_type", JsonSchemaProperty.STRING)
                .addOptionalParameter("major", JsonSchemaProperty.STRING)
                .addOptionalParameter("equipment_name", JsonSchemaProperty.STRING)
                .addOptionalParameter("top_k", JsonSchemaProperty.STRING)
                .build());
        specs.add(ToolSpecification.builder()
                .name("findSimilarOrders")
                .description("检索某设备的历史维修工单（2026-10 至 2026-11），返回相似工单、负责人、部位、等级统计与建议负责人排名。")
                .addParameter("device_name", JsonSchemaProperty.STRING)
                .addOptionalParameter("fault_desc", JsonSchemaProperty.STRING)
                .addOptionalParameter("top_k", JsonSchemaProperty.STRING)
                .build());
        specs.add(ToolSpecification.builder()
                .name("draftWorkOrder")
                .description("生成检修工单草稿（不直接落库，需班组长确认）。设备、负责人、等级都会做入库校验，不传等级/负责人时按历史工单众数推荐。")
                .addParameter("device_name", JsonSchemaProperty.STRING)
                .addOptionalParameter("part_name", JsonSchemaProperty.STRING)
                .addOptionalParameter("project_name", JsonSchemaProperty.STRING)
                .addOptionalParameter("content", JsonSchemaProperty.STRING)
                .addOptionalParameter("repair_level", JsonSchemaProperty.STRING)
                .addOptionalParameter("maintenance_level", JsonSchemaProperty.STRING)
                .addOptionalParameter("suggested_owner", JsonSchemaProperty.STRING)
                .build());
        specs.add(ToolSpecification.builder()
                .name("statFault")
                .description("按月份范围、设备类型、故障级别统计故障次数与停机时长（小时），并给出分级占比。")
                .addOptionalParameter("start_month", JsonSchemaProperty.STRING)
                .addOptionalParameter("end_month", JsonSchemaProperty.STRING)
                .addOptionalParameter("equipment_type", JsonSchemaProperty.STRING)
                .addOptionalParameter("level", JsonSchemaProperty.STRING)
                .build());
        specs.add(ToolSpecification.builder()
                .name("querySpare")
                .description("查询备件物料的编码、名称、归一单位与内部附加价，支持物料名称关键词或编码。")
                .addParameter("keyword", JsonSchemaProperty.STRING)
                .addOptionalParameter("top_k", JsonSchemaProperty.STRING)
                .build());
        return specs;
    }

    // ================================================================== 统一入口
    public ToolResult call(String name, Map<String, Object> args) {
        Map<String, Object> a = args == null ? new LinkedHashMap<>() : args;
        try {
            return switch (name) {
                case "queryDevice" -> toolQueryDevice(a);
                case "searchStandard" -> toolSearchStandard(a);
                case "findSimilarOrders" -> toolFindSimilarOrders(a);
                case "draftWorkOrder" -> toolDraftWorkOrder(a);
                case "statFault" -> toolStatFault(a);
                case "querySpare" -> toolQuerySpare(a);
                default -> ToolResult.fail("未知工具", "工具「" + name + "」未注册");
            };
        } catch (IllegalArgumentException e) {
            return ToolResult.fail("参数校验失败", "参数校验失败：" + e.getMessage());
        } catch (Exception e) {
            log.error("工具 {} 执行异常", name, e);
            return ToolResult.fail("工具执行异常", "工具执行异常：" + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ================================================================== 参数解析
    private static Object raw(Map<String, Object> args, String key) {
        return args.get(key);
    }

    private static String requiredStr(Map<String, Object> args, String key) {
        Object v = raw(args, key);
        if (v == null) throw new IllegalArgumentException(key + ": Field required");
        String s = String.valueOf(v).trim();
        if (s.isEmpty() && !(v instanceof String)) throw new IllegalArgumentException(key + ": 不能为空");
        return s;
    }

    private static String optStr(Map<String, Object> args, String key) {
        Object v = raw(args, key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String text(Map<String, Object> args, String key) {
        Object v = raw(args, key);
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static int intArg(Map<String, Object> args, String key, int def, int min, int max) {
        Object v = raw(args, key);
        int value = def;
        if (v instanceof Number n) value = n.intValue();
        else if (v instanceof String s && !s.isBlank()) {
            try {
                value = (int) Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                value = def;
            }
        }
        return Math.max(min, Math.min(max, value));
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private static double round(double v, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(v * factor) / factor;
    }

    private static Double f4(BigDecimal v) {
        return v == null ? null : round(v.doubleValue(), 4);
    }

    private static String normalizeMonth(String value) {
        if (value == null || value.isBlank()) return null;
        String text = value.trim();
        Matcher m = MONTH_FULL_RE.matcher(text);
        if (m.matches()) return m.group(1) + "-" + String.format("%02d", Integer.parseInt(m.group(2)));
        m = MONTH_SHORT_RE.matcher(text);
        if (m.matches()) return "2026-" + String.format("%02d", Integer.parseInt(m.group(1)));
        return text.isEmpty() ? null : text;
    }

    private static String normalizeMajor(String major) {
        if (major == null || major.isBlank()) return null;
        if (major.contains("电气") || major.equalsIgnoreCase("E")) return "电气";
        if (major.contains("机械")) return "机械";
        return major;
    }

    private static String equipmentItemField(Equipment e) {
        return null;
    }

    private static Map<String, Object> equipmentItem(Equipment e) {
        return map(
                "name", e.name(),
                "code", e.code(),
                "type_raw", e.typeRaw(),
                "type_norm", e.typeNorm(),
                "status", e.status(),
                "status_text", "1".equals(e.status()) ? "在用" : "停用",
                "manufacturer", e.manufacturer(),
                "commissioned_date", e.commissionedDate(),
                "is_main", e.name() != null && MAIN_DEVICE_RE.matcher(e.name()).matches()
        );
    }

    // ================================================================== queryDevice
    private ToolResult toolQueryDevice(Map<String, Object> args) {
        String q = requiredStr(args, "query").trim();
        List<Equipment> items = new ArrayList<>();
        String matchMode = "none";

        List<Equipment> exactName = repo.equipmentByName(q);
        if (!exactName.isEmpty()) {
            items = exactName;
            matchMode = "exact_name";
        } else {
            List<Equipment> exactCode = repo.equipmentByCode(q);
            if (!exactCode.isEmpty()) {
                items = exactCode;
                matchMode = "exact_code";
            }
        }
        if (items.isEmpty()) {
            items = repo.searchEquipment(q, 12);
            matchMode = items.isEmpty() ? "none" : "fuzzy";
        }
        if (items.isEmpty() && Normalizer.EQUIPMENT_TYPES.contains(q)) {
            items = repo.equipmentByType(q, 12);
            matchMode = items.isEmpty() ? "none" : "type";
        }

        boolean found = !items.isEmpty();
        boolean ambiguous = found && items.size() > 1 && ("exact_name".equals(matchMode) || "fuzzy".equals(matchMode));
        List<Map<String, Object>> itemMaps = new ArrayList<>();
        for (Equipment e : items.subList(0, Math.min(items.size(), 8))) itemMaps.add(equipmentItem(e));
        Map<String, Object> data = map(
                "query", q,
                "found", found,
                "count", items.size(),
                "ambiguous", ambiguous,
                "match_mode", matchMode,
                "items", itemMaps
        );
        String summary;
        if (!found) {
            summary = "未找到设备「" + q + "」";
        } else if (items.size() == 1) {
            Equipment e = items.get(0);
            summary = "命中设备 " + e.name() + "（" + e.typeNorm() + "，位号 " + e.code() + "，" + ("1".equals(e.status()) ? "在用" : "停用") + "）";
        } else {
            List<String> names = new ArrayList<>();
            for (Equipment e : items.subList(0, Math.min(items.size(), 5))) names.add(e.name());
            summary = "匹配到 " + items.size() + " 条设备记录：" + String.join("、", names);
        }
        return ToolResult.ok(data, summary);
    }

    // ================================================================== searchStandard
    private ToolResult toolSearchStandard(Map<String, Object> args) {
        String keyword = requiredStr(args, "keyword").trim();
        if (keyword.isEmpty()) throw new IllegalArgumentException("keyword: 不能为空");
        String equipmentType = optStr(args, "equipment_type");
        String major = normalizeMajor(optStr(args, "major"));
        String equipmentName = optStr(args, "equipment_name");
        int topK = intArg(args, "top_k", 5, 1, 10);

        Map<String, Object> result = retriever.search(keyword, equipmentType, major, equipmentName, topK);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        String summary;
        if (items != null && !items.isEmpty()) {
            Map<String, Object> top = items.get(0);
            summary = "检索「" + keyword + "」：直接命中 " + result.get("keyword_direct_hits") + " 条，"
                    + "扩展命中 " + result.get("keyword_expanded_hits") + " 条，语义召回 " + result.get("semantic_hits") + " 条；"
                    + "Top1=第" + top.get("seq") + "条 " + top.get("inspect_part") + "（" + top.get("equipment_type") + "/" + top.get("inspect_major") + "）";
        } else {
            summary = "检索「" + keyword + "」未命中任何标准";
        }
        return ToolResult.ok(result, summary);
    }

    // ================================================================== findSimilarOrders / 相似工单核心
    private Map<String, Object> similarOrdersData(String deviceName, String faultDesc, int topK) {
        String desc = faultDesc == null ? "" : faultDesc;
        List<String> terms = desc.isEmpty() ? List.of() : Synonyms.extractTerms(desc);
        List<String> coreTerms = new ArrayList<>();
        for (String t : terms) if (Synonyms.PRIORITY_TERMS.contains(t)) coreTerms.add(t);
        String corpusKeyword = !coreTerms.isEmpty() ? coreTerms.get(0) : (!terms.isEmpty() ? terms.get(0) : "");

        long corpusHits = corpusKeyword.isEmpty() ? 0 : repo.countOrdersContaining(corpusKeyword);
        List<MaintenanceOrder> deviceOrders = repo.ordersByDevice(deviceName);
        Map<String, Integer> deviceOwners = countBy(deviceOrders, MaintenanceOrder::ownerName);

        // 主短语：故障描述里命中的最长领域词（如「堵料开关」），避免泛词把不相关工单带进来
        Set<String> groupTerms = new LinkedHashSet<>();
        for (List<String> g : Synonyms.SYNONYM_GROUPS) groupTerms.addAll(g);
        List<String> phraseHits = new ArrayList<>();
        for (String t : groupTerms) if (t != null && !t.isEmpty() && desc.contains(t)) phraseHits.add(t);
        phraseHits.sort((a, b) -> Integer.compare(b.length(), a.length()));
        String primaryPhrase = phraseHits.isEmpty() ? "" : phraseHits.get(0);

        List<MaintenanceOrder> qualified = new ArrayList<>();
        if (!primaryPhrase.isEmpty()) {
            for (MaintenanceOrder o : deviceOrders) if (haystack(o).contains(primaryPhrase)) qualified.add(o);
            if (qualified.isEmpty() && primaryPhrase.length() >= 3) {
                List<String> fallback = new ArrayList<>();
                for (String t : coreTerms) if (t.length() >= 2 && fallback.size() < 6) fallback.add(t);
                for (MaintenanceOrder o : deviceOrders) {
                    String h = haystack(o);
                    if (fallback.stream().anyMatch(h::contains)) qualified.add(o);
                }
            }
        } else if (!terms.isEmpty()) {
            List<String> strict = new ArrayList<>();
            for (String t : terms) {
                if ((Synonyms.PRIORITY_TERMS.contains(t) && t.length() >= 3) || t.length() >= 4) {
                    if (strict.size() < 6) strict.add(t);
                }
            }
            List<String> use = strict.isEmpty() ? terms.subList(0, Math.min(terms.size(), 4)) : strict;
            for (MaintenanceOrder o : deviceOrders) {
                String h = haystack(o);
                if (use.stream().anyMatch(h::contains)) qualified.add(o);
            }
        }

        List<ScoredOrder> scored = new ArrayList<>();
        for (MaintenanceOrder o : qualified) {
            String h = haystack(o);
            double score = 0.0;
            List<String> matched = new ArrayList<>();
            for (String t : terms) {
                if (t != null && !t.isEmpty() && h.contains(t)) {
                    score += Synonyms.PRIORITY_TERMS.contains(t) ? 3.0 : 1.0;
                    matched.add(t);
                }
            }
            if (!primaryPhrase.isEmpty() && h.contains(primaryPhrase)) score += 6.0;
            if (!desc.isEmpty() && h.contains(desc)) score += 5.0;
            scored.add(new ScoredOrder(score, o, matched));
        }
        scored.sort((a, b) -> {
            int c = Double.compare(b.score, a.score);
            if (c != 0) return c;
            long ta = a.order.startTime() == null ? 0L : a.order.startTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            long tb = b.order.startTime() == null ? 0L : b.order.startTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            return Long.compare(tb, ta);
        });
        List<MaintenanceOrder> matchedOrders = new ArrayList<>();
        for (ScoredOrder s : scored) matchedOrders.add(s.order);

        List<MaintenanceOrder> base = matchedOrders.isEmpty() ? deviceOrders : matchedOrders.subList(0, Math.min(matchedOrders.size(), 20));
        String repairMode = mostCommon(base, MaintenanceOrder::repairLevel);
        String maintMode = mostCommon(base, MaintenanceOrder::maintenanceLevel);

        Map<String, Integer> matchedOwnerCounts = countBy(matchedOrders, MaintenanceOrder::ownerName);
        List<String> ownerNames = new ArrayList<>(matchedOwnerCounts.keySet());
        ownerNames.sort((a, b) -> {
            int c = Integer.compare(matchedOwnerCounts.getOrDefault(b, 0), matchedOwnerCounts.getOrDefault(a, 0));
            if (c != 0) return c;
            return Integer.compare(deviceOwners.getOrDefault(b, 0), deviceOwners.getOrDefault(a, 0));
        });
        List<Map<String, Object>> ownerRanking = new ArrayList<>();
        for (String name : ownerNames) {
            String empNo = null;
            for (MaintenanceOrder o : matchedOrders) {
                if (name.equals(o.ownerName()) && o.ownerNo() != null && !o.ownerNo().isEmpty()) {
                    empNo = o.ownerNo();
                    break;
                }
            }
            ownerRanking.add(map(
                    "name", name,
                    "emp_no", empNo,
                    "matched_count", matchedOwnerCounts.getOrDefault(name, 0),
                    "device_order_count", deviceOwners.getOrDefault(name, 0)
            ));
        }
        if (ownerRanking.isEmpty()) {
            List<String> names = new ArrayList<>(deviceOwners.keySet());
            names.sort((a, b) -> Integer.compare(deviceOwners.getOrDefault(b, 0), deviceOwners.getOrDefault(a, 0)));
            for (String name : names.subList(0, Math.min(names.size(), 3))) {
                String empNo = null;
                for (MaintenanceOrder o : deviceOrders) {
                    if (name.equals(o.ownerName()) && o.ownerNo() != null && !o.ownerNo().isEmpty()) {
                        empNo = o.ownerNo();
                        break;
                    }
                }
                ownerRanking.add(map(
                        "name", name,
                        "emp_no", empNo,
                        "matched_count", 0,
                        "device_order_count", deviceOwners.getOrDefault(name, 0)
                ));
            }
        }

        List<Map<String, Object>> items = new ArrayList<>();
        int itemLimit = Math.min(scored.size(), Math.max(1, topK));
        for (int i = 0; i < itemLimit; i++) {
            ScoredOrder s = scored.get(i);
            MaintenanceOrder o = s.order;
            List<String> matched = s.matched.subList(0, Math.min(s.matched.size(), 6));
            items.add(map(
                    "start_time", o.startTime() == null ? null : o.startTime().format(DAY),
                    "device_name", o.deviceName(),
                    "project_name", o.projectName(),
                    "part_name", o.partName(),
                    "owner_name", o.ownerName(),
                    "owner_no", o.ownerNo(),
                    "repair_level", o.repairLevel(),
                    "maintenance_level", o.maintenanceLevel(),
                    "major", o.major(),
                    "flow", o.flow(),
                    "content", o.content(),
                    "score", round(s.score, 2),
                    "matched_terms", matched
            ));
        }

        return map(
                "device_name", deviceName,
                "fault_desc", desc,
                "primary_phrase", primaryPhrase,
                "corpus_keyword", corpusKeyword,
                "corpus_hit_count", corpusHits,
                "device_order_count", deviceOrders.size(),
                "matched_count", scored.size(),
                "repair_level_mode", repairMode,
                "maintenance_level_mode", maintMode,
                "owner_ranking", ownerRanking.subList(0, Math.min(ownerRanking.size(), 5)),
                "items", items
        );
    }

    private static String haystack(MaintenanceOrder o) {
        List<String> parts = new ArrayList<>();
        if (o.content() != null && !o.content().isEmpty()) parts.add(o.content());
        if (o.projectName() != null && !o.projectName().isEmpty()) parts.add(o.projectName());
        if (o.partName() != null && !o.partName().isEmpty()) parts.add(o.partName());
        return String.join(" ", parts);
    }

    private static Map<String, Integer> countBy(List<MaintenanceOrder> orders, Function<MaintenanceOrder, String> getter) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (MaintenanceOrder o : orders) {
            String key = getter.apply(o);
            if (key != null && !key.isEmpty()) counts.merge(key, 1, Integer::sum);
        }
        return counts;
    }

    private static String mostCommon(List<MaintenanceOrder> orders, Function<MaintenanceOrder, String> getter) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (MaintenanceOrder o : orders) {
            String key = getter.apply(o);
            if (key != null && !key.isEmpty()) counts.merge(key, 1, Integer::sum);
        }
        String best = null;
        int bestCount = -1;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount) {
                best = e.getKey();
                bestCount = e.getValue();
            }
        }
        return best;
    }

    private record ScoredOrder(double score, MaintenanceOrder order, List<String> matched) {
    }

    private ToolResult toolFindSimilarOrders(Map<String, Object> args) {
        String deviceName = requiredStr(args, "device_name").trim();
        if (deviceName.isEmpty()) throw new IllegalArgumentException("device_name: 不能为空");
        String faultDesc = text(args, "fault_desc").trim();
        int topK = intArg(args, "top_k", 5, 1, 10);
        Map<String, Object> data = similarOrdersData(deviceName, faultDesc, topK);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
        String summary;
        if (items != null && !items.isEmpty()) {
            Map<String, Object> first = items.get(0);
            summary = deviceName + " 历史工单 " + data.get("device_order_count") + " 条，相关命中 " + data.get("matched_count") + " 条；"
                    + "全库含「" + data.get("corpus_keyword") + "」" + data.get("corpus_hit_count") + " 条；"
                    + "Top1 为 " + first.get("start_time") + " " + first.get("project_name");
        } else {
            summary = deviceName + " 无相关历史工单（设备工单总数 " + data.get("device_order_count") + "）";
        }
        return ToolResult.ok(data, summary);
    }

    // ================================================================== draftWorkOrder
    @SuppressWarnings("unchecked")
    private ToolResult toolDraftWorkOrder(Map<String, Object> args) {
        String deviceNameArg = requiredStr(args, "device_name").trim();
        if (deviceNameArg.isEmpty()) throw new IllegalArgumentException("device_name: 不能为空");
        String partArg = optStr(args, "part_name");
        String projectArg = optStr(args, "project_name");
        String contentArg = text(args, "content");
        String repairArg = optStr(args, "repair_level");
        String maintArg = optStr(args, "maintenance_level");
        String ownerArg = optStr(args, "suggested_owner");

        Optional<Equipment> devOpt = repo.findEquipmentByName(deviceNameArg);
        if (devOpt.isEmpty()) {
            return ToolResult.fail("设备校验失败", "设备「" + deviceNameArg + "」不在设备台账中，不能生成工单草稿");
        }
        Equipment device = devOpt.get();
        String statusNote = "1".equals(device.status()) ? "在用" : "停用";

        String simDesc = !contentArg.isEmpty() ? contentArg : (projectArg != null ? projectArg : "");
        Map<String, Object> sim = similarOrdersData(device.name(), simDesc, 5);
        List<Map<String, Object>> candidates = (List<Map<String, Object>>) sim.get("owner_ranking");

        String ownerName = null;
        String ownerNo = null;
        if (ownerArg != null) {
            Optional<Staff> staff = repo.findStaffByName(ownerArg);
            String historyNo = repo.firstOwnerNo(ownerArg);
            if (staff.isEmpty() && historyNo == null) {
                return ToolResult.fail("负责人校验失败", "负责人「" + ownerArg + "」不存在于人员库或历史工单中");
            }
            ownerName = ownerArg;
            ownerNo = historyNo != null ? historyNo : staff.map(Staff::userId).orElse(null);
        } else if (candidates != null && !candidates.isEmpty()) {
            Map<String, Object> first = candidates.get(0);
            ownerName = (String) first.get("name");
            ownerNo = (String) first.get("emp_no");
            Optional<Staff> staff = repo.findStaffByName(ownerName);
            if (staff.isEmpty()) {
                ownerName = null;
                ownerNo = null;
            }
        }

        String repairLevel = Normalizer.normalizeLevel(repairArg);
        if (repairLevel == null) repairLevel = (String) sim.get("repair_level_mode");
        if (repairLevel == null) repairLevel = "Ⅲ";
        String maintenanceLevel = Normalizer.normalizeLevel(maintArg);
        if (maintenanceLevel == null) maintenanceLevel = (String) sim.get("maintenance_level_mode");
        if (maintenanceLevel == null) maintenanceLevel = "Ⅱ";
        if (!Normalizer.LEVELS.contains(repairLevel) || !Normalizer.LEVELS.contains(maintenanceLevel)) {
            return ToolResult.fail("等级校验失败",
                    "起修等级/维修等级必须为 Ⅰ、Ⅱ、Ⅲ 之一，收到：" + repairArg + "/" + maintArg);
        }

        List<Map<String, Object>> simItems = (List<Map<String, Object>>) sim.get("items");
        Map<String, Object> firstItem = simItems == null || simItems.isEmpty() ? Map.of() : simItems.get(0);
        String partName = firstNonBlank(partArg, (String) firstItem.get("part_name"), "待现场确认部位");
        String projectName = projectArg != null ? projectArg
                : firstNonBlank((String) firstItem.get("project_name"),
                device.name() + " " + (contentArg.isEmpty() ? "检修" : contentArg.substring(0, Math.min(40, contentArg.length()))), null);
        String content = contentArg.isEmpty() ? projectName : contentArg;

        Map<String, Object> draft = map(
                "device_name", device.name(),
                "device_code", device.code(),
                "device_type", device.typeNorm(),
                "device_status", statusNote,
                "part_name", partName,
                "project_name", cut(projectName, 255),
                "content", cut(content, 1000),
                "repair_level", repairLevel,
                "maintenance_level", maintenanceLevel,
                "suggested_owner", ownerName,
                "owner_no", ownerNo,
                "owner_candidates", candidates == null ? List.of() : candidates.subList(0, Math.min(candidates.size(), 3)),
                "levels_basis", map(
                        "repair", repairArg != null ? "调用方指定" : "匹配工单众数（" + sim.get("matched_count") + " 条）",
                        "maintenance", maintArg != null ? "调用方指定" : "匹配工单众数（" + sim.get("matched_count") + " 条）",
                        "owner", ownerArg != null ? "调用方指定" : "匹配工单负责人频次 + 设备历史工单量"
                )
        );
        Map<String, Object> data = map(
                "draft", draft,
                "basis", map("similar_count", sim.get("matched_count"), "corpus_keyword", sim.get("corpus_keyword"))
        );
        String summary = "生成工单草稿：" + device.name() + " / " + partName + " / 起修" + repairLevel + " / 维修" + maintenanceLevel + " / 建议负责人 " + (ownerName == null ? "待定" : ownerName);
        return ToolResult.ok(data, summary);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return null;
    }

    private static String cut(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    // ================================================================== statFault
    private ToolResult toolStatFault(Map<String, Object> args) {
        String startMonth = normalizeMonth(optStr(args, "start_month"));
        String endMonth = normalizeMonth(optStr(args, "end_month"));
        String eqType = optStr(args, "equipment_type");
        String level = Normalizer.normalizeLevel(optStr(args, "level"));

        List<FaultStat> rows = repo.allFaultStats();
        List<FaultStat> filtered = new ArrayList<>();
        for (FaultStat r : rows) {
            String month = r.month() == null ? "" : r.month();
            if (startMonth != null && month.compareTo(startMonth) < 0) continue;
            if (endMonth != null && month.compareTo(endMonth) > 0) continue;
            if (eqType != null && !eqType.equals(r.equipmentType())) continue;
            if (level != null && !level.equals(Normalizer.normalizeLevel(r.faultLevel()))) continue;
            filtered.add(r);
        }

        int totalCount = 0;
        double totalHoursRaw = 0.0;
        for (FaultStat r : filtered) {
            totalCount += r.faultCount() == null ? 0 : r.faultCount();
            totalHoursRaw += r.faultHours() == null ? 0.0 : r.faultHours().doubleValue();
        }
        double totalHours = round(totalHoursRaw, 2);

        List<Map<String, Object>> byLevel = new ArrayList<>();
        for (String lv : Normalizer.LEVELS) {
            int cnt = 0;
            double hrsRaw = 0.0;
            for (FaultStat r : filtered) {
                if (lv.equals(Normalizer.normalizeLevel(r.faultLevel()))) {
                    cnt += r.faultCount() == null ? 0 : r.faultCount();
                    hrsRaw += r.faultHours() == null ? 0.0 : r.faultHours().doubleValue();
                }
            }
            double hrs = round(hrsRaw, 2);
            Map<String, Object> entry = map(
                    "level", lv,
                    "count", cnt,
                    "hours", hrs,
                    "avg_hours", cnt > 0 ? round(hrs / cnt, 2) : 0.0,
                    "count_share", totalCount > 0 ? round(cnt * 100.0 / totalCount, 1) : 0.0,
                    "hours_share", totalHours > 0 ? round(hrs * 100.0 / totalHours, 1) : 0.0
            );
            if (cnt > 0) byLevel.add(entry);
        }

        Map<String, Map<String, Object>> byTypeMap = new LinkedHashMap<>();
        for (FaultStat r : filtered) {
            String key = r.equipmentType() == null || r.equipmentType().isBlank() ? "未知" : r.equipmentType();
            Map<String, Object> entry = byTypeMap.computeIfAbsent(key, k -> map("equipment_type", k, "count", 0, "hours", 0.0));
            entry.put("count", ((Integer) entry.get("count")) + (r.faultCount() == null ? 0 : r.faultCount()));
            double curHours = (Double) entry.get("hours");
            double addHours = r.faultHours() == null ? 0.0 : r.faultHours().doubleValue();
            entry.put("hours", round(curHours + addHours, 2));
        }
        List<Map<String, Object>> typeList = new ArrayList<>(byTypeMap.values());
        typeList.sort((a, b) -> {
            int c = Integer.compare((Integer) b.get("count"), (Integer) a.get("count"));
            if (c != 0) return c;
            return Double.compare((Double) b.get("hours"), (Double) a.get("hours"));
        });

        List<String> months = new ArrayList<>();
        for (FaultStat r : filtered) {
            if (r.month() != null && !r.month().isEmpty() && !months.contains(r.month())) months.add(r.month());
        }
        months.sort(Comparator.naturalOrder());

        Map<String, Object> data = map(
                "filters", map("start_month", startMonth, "end_month", endMonth, "equipment_type", eqType, "level", level),
                "months", months,
                "row_count", filtered.size(),
                "total_count", totalCount,
                "total_hours", totalHours,
                "by_level", byLevel,
                "by_type", typeList.subList(0, Math.min(typeList.size(), 8))
        );
        String scope = (startMonth != null ? startMonth : "最早") + "至" + (endMonth != null ? endMonth : "最新");
        if (eqType != null) scope += "·" + eqType;
        if (level != null) scope += "·" + level + "级";
        String summary = "故障统计（" + scope + "）：共 " + totalCount + " 次、" + totalHours + " 小时，" + filtered.size() + " 条统计行";
        return ToolResult.ok(data, summary);
    }

    // ================================================================== querySpare
    private ToolResult toolQuerySpare(Map<String, Object> args) {
        String keyword = requiredStr(args, "keyword").trim();
        if (keyword.isEmpty()) throw new IllegalArgumentException("keyword: 不能为空");
        int topK = intArg(args, "top_k", 5, 1, 10);

        List<String> terms = new ArrayList<>(Synonyms.extractTerms(keyword));
        if (terms.isEmpty()) terms.add(keyword);
        if (terms.size() > 14) terms = new ArrayList<>(terms.subList(0, 14));

        List<SparePart> rows = repo.allSpareParts();
        // 按物料编码取最近一次业务记录作为代表
        Map<String, SparePart> latest = new LinkedHashMap<>();
        for (SparePart r : rows) {
            if (r.materialCode() == null || r.materialCode().isEmpty()) continue;
            SparePart cur = latest.get(r.materialCode());
            LocalDateTime rt = r.bizTime() == null ? LocalDateTime.MIN : r.bizTime();
            LocalDateTime ct = cur == null || cur.bizTime() == null ? LocalDateTime.MIN : cur.bizTime();
            if (cur == null || rt.isAfter(ct)) latest.put(r.materialCode(), r);
        }

        List<SparePart> exactRows = new ArrayList<>();
        for (SparePart r : latest.values()) {
            if (keyword.equals(r.materialCode()) || (r.materialName() != null && r.materialName().contains(keyword))) exactRows.add(r);
        }
        List<SparePart> pool = exactRows.isEmpty() ? new ArrayList<>(latest.values()) : exactRows;

        List<SpareMatch> matched = new ArrayList<>();
        for (SparePart r : pool) {
            String name = r.materialName() == null ? "" : r.materialName();
            boolean anyTerm = false;
            for (String t : terms) if (name.contains(t)) { anyTerm = true; break; }
            if (!keyword.equals(r.materialCode()) && !name.contains(keyword) && !anyTerm) continue;
            List<String> matchedTerms = new ArrayList<>();
            double score = 0.0;
            for (String t : terms) {
                if (name.contains(t)) {
                    matchedTerms.add(t);
                    score += Synonyms.PRIORITY_TERMS.contains(t) ? 3.0 : 1.0;
                }
            }
            if (!keyword.isEmpty() && name.contains(keyword)) score += 5.0;
            if (keyword.equals(r.materialCode())) score += 10.0;
            if (score <= 0) continue;
            matched.add(new SpareMatch(score, r, matchedTerms));
        }
        matched.sort((a, b) -> {
            int c = Double.compare(b.score, a.score);
            if (c != 0) return c;
            return String.valueOf(a.part.materialCode()).compareTo(String.valueOf(b.part.materialCode()));
        });

        List<Map<String, Object>> items = new ArrayList<>();
        int limit = Math.min(matched.size(), Math.max(1, topK));
        for (int i = 0; i < limit; i++) {
            SpareMatch m = matched.get(i);
            SparePart r = m.part;
            items.add(map(
                    "material_code", r.materialCode(),
                    "material_name", r.materialName(),
                    "unit_raw", r.unitRaw(),
                    "unit_norm", r.unitNorm(),
                    "internal_price", f4(r.internalPrice()),
                    "outbound_qty", f4(r.outboundQty()),
                    "latest_time", r.bizTime() == null ? null : r.bizTime().format(MINUTE),
                    "category_name", r.categoryName(),
                    "matched_terms", m.terms.subList(0, Math.min(m.terms.size(), 5))
            ));
        }
        Map<String, Object> data = map(
                "keyword", keyword,
                "total_matched_materials", matched.size(),
                "items", items,
                "unit_note", UNIT_NOTE
        );
        String summary;
        if (!items.isEmpty()) {
            Map<String, Object> first = items.get(0);
            String name = String.valueOf(first.get("material_name"));
            String shortName = name.length() <= 24 ? name : name.substring(0, 24);
            summary = "备件检索「" + keyword + "」命中 " + matched.size() + " 种物料，Top1=" + first.get("material_code") + " "
                    + shortName + "（" + first.get("internal_price") + " 元/" + first.get("unit_norm") + "）";
        } else {
            summary = "备件库未检索到「" + keyword + "」相关物料";
        }
        return ToolResult.ok(data, summary);
    }

    private record SpareMatch(double score, SparePart part, List<String> terms) {
    }

    @SuppressWarnings("unused")
    private static double bd(BigDecimal v) {
        return v.setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    @SuppressWarnings("unused")
    private static Set<String> unused() {
        return new HashSet<>();
    }
}