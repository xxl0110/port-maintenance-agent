package com.porthub.maintenance.agent;

import com.porthub.maintenance.normalize.Normalizer;
import com.porthub.maintenance.repo.DataRepository;
import com.porthub.maintenance.retrieval.Synonyms;
import org.springframework.stereotype.Component;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 本地规则规划器（降级模式）：意图路由 + 关键词抽取 + 固定工具链 + 模板拼装。 */
@Component
public class RulePlanner {
    @FunctionalInterface
    public interface RunTool {
        ToolResult run(String name, Map<String, Object> args);
    }

    public record PlanResult(String intent, String answer, String status, Map<String, Object> draft) {
        public static PlanResult of(String intent, String answer) {
            return new PlanResult(intent, answer, "ok", null);
        }

        public static PlanResult of(String intent, String answer, String status) {
            return new PlanResult(intent, answer, status, null);
        }
    }

    private static final Pattern MAIN_DEVICE_RE = Pattern.compile("^(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH|DL)\\d+(?:-\\d+)?$");
    private static final Pattern MONTHS_FULL = Pattern.compile("(20\\d{2})\\s*[年\\-/.]\\s*(\\d{1,2})\\s*月?");
    private static final Pattern MONTHS_SHORT = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*月");
    private static final Pattern LEVEL_RE = Pattern.compile("(Ⅰ级|Ⅱ级|Ⅲ级|I{1,3}级|一级|二级|三级)");
    private static final Pattern SPARE_CLEAN_RE = Pattern.compile("(请问|帮我|查一下|查询|看看|备件|物料|库存|多少钱|价格|单价|是多少|多少|领用|采购|有没有|有哪些|情况|信息|的|吗|呢|？|\\?|，|,|。|\\s)+");
    private static final Pattern KEYWORD_CLEAN_RE = Pattern.compile("(请问|帮我|查一下|查询|看一下|检查标准|检查项目|检查周期|检查要求|有哪些|是什么|怎么|如何|电气|机械|标准|规程|要求|的|吗|呢|？|\\?|，|,|。|、|\\s)+");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern STRIP_EDGE = Pattern.compile("^[ 是]+|[ 是]+$");

    private static final List<String> ACTION_WORDS = List.of(
            "堵", "缺失", "损坏", "漏油", "漏", "异响", "故障", "更换", "改造", "报警", "失灵",
            "开裂", "过热", "跑偏", "停机", "处理", "检修", "工单", "维修", "怎么办", "修");
    private static final List<String> STANDARD_WORDS = List.of("标准", "规程", "检查项目", "检查周期", "检查标准", "检查要求", "怎么检查", "如何检查");
    private static final List<String> DEVICE_WORDS = List.of("台账", "设备信息", "设备状态", "是什么设备", "什么设备", "查设备", "投用日期", "生产厂家", "哪个部门");
    private static final List<String> ELECTRIC_WORDS = List.of("电气", "开关", "变频", "电缆", "电机", "接线", "保护", "报警", "漏电", "配电", "端子", "限位");
    private static final List<String> MECHANICAL_WORDS = List.of("机械", "润滑", "油脂", "轴承", "滚筒", "托辊", "减速机", "制动", "液压", "漏油", "异响", "振动", "焊缝", "螺栓");
    private static final List<String> SPARE_WORDS = List.of("备件", "物料", "库存", "多少钱", "价格", "单价", "领用");
    private static final List<String> STAT_WORDS = List.of("故障统计", "故障数", "故障次数", "停机时长", "故障时长", "统计", "故障分布", "故障级别", "各故障");
    private static final List<String> DECISION_WORDS = List.of("要停机", "怎么处理", "怎么办", "需要处理", "检修", "维修", "工单");

    private final DataRepository repo;

    public RulePlanner(DataRepository repo) {
        this.repo = repo;
    }

    // ================================================================== 入口
    public PlanResult run(String message, String deviceHint, RunTool runTool) {
        String msg = message == null ? "" : message.strip();
        String device = resolveDevice(msg, deviceHint);
        String intent = classify(msg, device);
        return switch (intent) {
            case "spare_query" -> handleSpare(msg, runTool);
            case "fault_analysis" -> handleStat(msg, runTool);
            case "standard_search" -> handleStandard(msg, device, runTool);
            case "device_query" -> handleDevice(msg, device, runTool);
            case "work_order_draft" -> handleWorkOrder(msg, device, runTool);
            default -> clarify();
        };
    }

    // ================================================================== 意图与实体
    private static boolean anyIn(String text, List<String> words) {
        for (String w : words) if (text.contains(w)) return true;
        return false;
    }

    private static String firstIn(String text, List<String> words) {
        for (String w : words) if (text.contains(w)) return w;
        return null;
    }

    private String resolveDevice(String message, String hint) {
        if (hint != null && !hint.isBlank()) return hint.strip();
        List<String> codes = Synonyms.extractDeviceCodes(message);
        if (!codes.isEmpty()) return codes.get(0);
        String upper = message.toUpperCase();
        List<String> mainNames = new ArrayList<>();
        for (String n : repo.equipmentNames()) {
            if (n != null && MAIN_DEVICE_RE.matcher(n).matches()) mainNames.add(n);
        }
        mainNames.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String name : mainNames) {
            if (upper.contains(name.toUpperCase())) return name;
        }
        return null;
    }

    private String classify(String message, String device) {
        if (anyIn(message, SPARE_WORDS)) return "spare_query";
        if (anyIn(message, STAT_WORDS)) return "fault_analysis";
        boolean hasAction = anyIn(message, ACTION_WORDS);
        boolean hasStandard = anyIn(message, STANDARD_WORDS);
        boolean hasDeviceWord = anyIn(message, DEVICE_WORDS);
        boolean decision = anyIn(message, DECISION_WORDS);
        if (device != null && hasAction && (decision || !hasStandard)) return "work_order_draft";
        if (hasStandard) return "standard_search";
        if (device != null && hasDeviceWord) return "device_query";
        if (device != null && hasAction) return "work_order_draft";
        if (device != null) return "device_query";
        if (anyIn(message, Normalizer.EQUIPMENT_TYPES) && hasStandard) return "standard_search";
        return "clarify";
    }

    private String extractKeyword(String message, String deviceName) {
        String text = message;
        if (deviceName != null && !deviceName.isEmpty()) {
            text = Pattern.compile(Pattern.quote(deviceName), Pattern.CASE_INSENSITIVE).matcher(text).replaceAll(" ");
        }
        List<String> allTerms = new ArrayList<>();
        for (List<String> g : Synonyms.SYNONYM_GROUPS) allTerms.addAll(g);
        List<String> hits = new ArrayList<>();
        for (String t : allTerms) if (text.contains(t)) hits.add(t);
        hits.sort((a, b) -> Integer.compare(b.length(), a.length()));
        if (!hits.isEmpty()) return hits.get(0);
        String cleaned = KEYWORD_CLEAN_RE.matcher(text).replaceAll(" ").strip();
        cleaned = MULTI_SPACE.matcher(cleaned).replaceAll(" ").strip();
        return !cleaned.isEmpty() ? cut(cleaned, 24) : cut(message, 24);
    }

    private String detectMajor(String message) {
        if (anyIn(message, ELECTRIC_WORDS)) return "电气";
        if (anyIn(message, MECHANICAL_WORDS)) return "机械";
        return null;
    }

    // ================================================================== 备件查询
    private PlanResult handleSpare(String message, RunTool runTool) {
        String keyword = SPARE_CLEAN_RE.matcher(message).replaceAll(" ").strip();
        keyword = MULTI_SPACE.matcher(keyword).replaceAll(" ").strip();
        keyword = STRIP_EDGE.matcher(keyword).replaceAll("").strip();
        if (keyword.isEmpty()) keyword = message.strip();
        ToolResult result = runTool.run("querySpare", map("keyword", keyword, "top_k", 5));
        if (!result.ok()) return PlanResult.of("spare_query", "备件查询失败：" + result.error(), "error");
        Map<String, Object> data = result.data();
        List<Map<String, Object>> items = list(data.get("items"));
        if (items.isEmpty()) {
            return PlanResult.of("spare_query",
                    "【结论】备件库中未找到与「" + keyword + "」匹配的物料。\n"
                            + "【建议】可改用物料编码（8 位数字）或更短的关键词（如「限位开关」「轴承」）重试。");
        }
        List<String> lines = new ArrayList<>();
        lines.add("【结论】备件库中与「" + keyword + "」相关的物料共 " + data.get("total_matched_materials") + " 种，按物料编码去重后列出前 " + items.size() + " 种。");
        lines.add("【备件明细】");
        int i = 1;
        for (Map<String, Object> it : items) {
            String unitNote = "";
            String unitRaw = s(it.get("unit_raw"));
            String unitNorm = s(it.get("unit_norm"));
            if (unitRaw != null && unitNorm != null && !unitRaw.equals(unitNorm)) {
                unitNote = "，原始单位 " + unitRaw + " 已归一为 " + unitNorm;
            }
            String latest = it.get("latest_time") == null ? "—" : s(it.get("latest_time"));
            lines.add(i + ". " + it.get("material_code") + " " + flat(s(it.get("material_name")), 56)
                    + "｜内部附加价 " + it.get("internal_price") + " 元/" + unitNorm + unitNote + "｜最近业务时间 " + latest);
            i++;
        }
        lines.add("【说明】" + data.get("unit_note") + "。价格仅供成本测算参考，实际领用请以仓库出库为准。");
        return PlanResult.of("spare_query", String.join("\n", lines));
    }

    // ================================================================== 故障统计
    private String[] parseMonths(String message) {
        TreeSet<String> months = new TreeSet<>();
        Matcher m = MONTHS_FULL.matcher(message);
        while (m.find()) months.add(m.group(1) + "-" + String.format("%02d", Integer.parseInt(m.group(2))));
        m = MONTHS_SHORT.matcher(message);
        while (m.find()) months.add("2026-" + String.format("%02d", Integer.parseInt(m.group(1))));
        if (months.isEmpty()) return new String[]{null, null};
        return new String[]{months.first(), months.last()};
    }

    private PlanResult handleStat(String message, RunTool runTool) {
        String[] months = parseMonths(message);
        String startMonth = months[0];
        String endMonth = months[1];
        String equipmentType = firstIn(message, Normalizer.EQUIPMENT_TYPES);
        Matcher lm = LEVEL_RE.matcher(message);
        String level = lm.find() ? Normalizer.normalizeLevel(lm.group(1)) : null;

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("start_month", startMonth);
        args.put("end_month", endMonth);
        args.put("equipment_type", equipmentType);
        args.put("level", level);
        ToolResult result = runTool.run("statFault", args);
        if (!result.ok()) return PlanResult.of("fault_analysis", "故障统计失败：" + result.error(), "error");
        Map<String, Object> data = result.data();
        int totalCount = num(data.get("total_count")).intValue();
        if (totalCount == 0) return PlanResult.of("fault_analysis", "【结论】所选条件下没有故障统计记录，请调整月份或筛选条件。");

        List<String> scopeParts = new ArrayList<>();
        if (startMonth != null || endMonth != null) {
            scopeParts.add((startMonth != null ? startMonth : "最早") + " 至 " + (endMonth != null ? endMonth : "最新"));
        }
        if (equipmentType != null) scopeParts.add(equipmentType);
        if (level != null) scopeParts.add(level + "级故障");
        String scope = scopeParts.isEmpty() ? "全部月份" : String.join("、", scopeParts);

        List<String> lines = new ArrayList<>();
        lines.add("【结论】" + scope + "：共发生故障 " + data.get("total_count") + " 次，累计停机 " + data.get("total_hours")
                + " 小时（基于 " + data.get("row_count") + " 条统计记录）。");
        lines.add("【分级统计】");
        List<Map<String, Object>> byLevel = list(data.get("by_level"));
        Map<String, Map<String, Object>> lvMap = new LinkedHashMap<>();
        for (Map<String, Object> lv : byLevel) {
            lvMap.put(s(lv.get("level")), lv);
            lines.add("- " + lv.get("level") + "级故障：" + lv.get("count") + " 次，" + lv.get("hours") + " 小时，平均 "
                    + lv.get("avg_hours") + " 小时/次，占次数 " + lv.get("count_share") + "%、占时长 " + lv.get("hours_share") + "%");
        }
        List<Map<String, Object>> byType = list(data.get("by_type"));
        if (!byType.isEmpty() && equipmentType == null) {
            lines.add("【设备类型分布（Top）】");
            for (int i = 0; i < Math.min(5, byType.size()); i++) {
                Map<String, Object> t = byType.get(i);
                lines.add("- " + t.get("equipment_type") + "：" + t.get("count") + " 次，" + t.get("hours") + " 小时");
            }
        }
        Map<String, Object> lv1 = lvMap.get("Ⅰ");
        Map<String, Object> lv3 = lvMap.get("Ⅲ");
        if (lv1 != null && lv3 != null && num(lv3.get("avg_hours")).doubleValue() > 0) {
            double avg3 = num(lv3.get("avg_hours")).doubleValue();
            double ratio = round(num(lv1.get("avg_hours")).doubleValue() / avg3, 1);
            lines.add("【分析】Ⅲ级故障占 " + lv3.get("count_share") + "% 的次数却只占 " + lv3.get("hours_share") + "% 的时长；"
                    + "Ⅰ级单次平均停机 " + lv1.get("avg_hours") + " 小时，是Ⅲ级（" + lv3.get("avg_hours") + " 小时）的 " + fmtNum(ratio) + " 倍。"
                    + "只按次数投放检修资源会低估高等级故障影响。");
        }
        lines.add("【口径】数据来自 04_设备故障（2026-10 至 2026-11 月 × 部门 × 设备类型 × 故障级别聚合表）。");
        return PlanResult.of("fault_analysis", String.join("\n", lines));
    }

    // ================================================================== 设备查询
    private PlanResult handleDevice(String message, String device, RunTool runTool) {
        String query = device;
        if (query == null) {
            String typeHit = firstIn(message, Normalizer.EQUIPMENT_TYPES);
            query = typeHit != null ? typeHit : message;
        }
        ToolResult result = runTool.run("queryDevice", map("query", query));
        if (!result.ok()) return PlanResult.of("device_query", "设备查询失败：" + result.error(), "error");
        Map<String, Object> data = result.data();
        if (!Boolean.TRUE.equals(data.get("found"))) {
            return PlanResult.of("device_query",
                    "【结论】设备台账中未找到「" + query + "」。\n【建议】请确认设备位号（如 SL8、CD11、BM11）或设备名称后重试。", "clarify");
        }
        List<Map<String, Object>> items = list(data.get("items"));
        if (Boolean.TRUE.equals(data.get("ambiguous")) && items.size() > 1) {
            List<String> lines = new ArrayList<>();
            lines.add("【结论】「" + query + "」匹配到 " + data.get("count") + " 条设备记录，请补充更精确的位号：");
            for (int i = 0; i < Math.min(6, items.size()); i++) {
                Map<String, Object> it = items.get(i);
                lines.add("- " + it.get("name") + "｜" + it.get("type_norm") + "｜位号 " + it.get("code") + "｜" + it.get("status_text"));
            }
            return PlanResult.of("device_query", String.join("\n", lines), "clarify");
        }
        Map<String, Object> e = items.get(0);
        List<String> lines = new ArrayList<>();
        lines.add("【结论】" + e.get("name") + " 是" + e.get("type_norm") + "（设备位号 " + e.get("code") + "），当前状态：" + e.get("status_text") + "。");
        lines.add("【台账信息】");
        lines.add("- 设备类型原始字段：" + orDash(e.get("type_raw")) + "（已按位号归一为 " + e.get("type_norm") + "）");
        lines.add("- 使用情况：" + e.get("status_text"));
        lines.add("- 生产厂家：" + orDash(e.get("manufacturer")));
        lines.add("- 投用日期：" + orDash(e.get("commissioned_date")));
        if (num(data.get("count")).intValue() > 1) lines.add("【提示】共有 " + data.get("count") + " 条同名记录，以上为第一条。");
        return PlanResult.of("device_query", String.join("\n", lines));
    }

    // ================================================================== 标准检索
    private PlanResult handleStandard(String message, String device, RunTool runTool) {
        String equipmentType = null;
        if (device != null) {
            ToolResult devRes = runTool.run("queryDevice", map("query", device));
            if (devRes.ok() && Boolean.TRUE.equals(devRes.data().get("found"))) {
                List<Map<String, Object>> devItems = list(devRes.data().get("items"));
                if (!devItems.isEmpty()) equipmentType = s(devItems.get(0).get("type_norm"));
            }
        }
        if (equipmentType == null) equipmentType = firstIn(message, Normalizer.EQUIPMENT_TYPES);
        String major = detectMajor(message);
        String keyword = extractKeyword(message, device);

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("keyword", keyword);
        args.put("equipment_type", equipmentType);
        args.put("major", major);
        args.put("equipment_name", device);
        args.put("top_k", 5);
        ToolResult result = runTool.run("searchStandard", args);
        if (!result.ok()) return PlanResult.of("standard_search", "标准检索失败：" + result.error(), "error");
        Map<String, Object> data = result.data();
        List<Map<String, Object>> items = list(data.get("items"));
        List<String> scopeParts = new ArrayList<>();
        if (equipmentType != null) scopeParts.add(equipmentType);
        if (major != null) scopeParts.add(major);
        String scope = scopeParts.isEmpty() ? "全部设备类型与专业" : String.join("、", scopeParts);
        if (items.isEmpty()) {
            return PlanResult.of("standard_search",
                    "【结论】在" + scope + "范围内未检索到与「" + keyword + "」相关的检查标准。\n【建议】换一种说法或补充设备类型后重试。", "clarify");
        }
        String hitNote = "关键词「" + keyword + "」直接命中 " + data.get("keyword_direct_hits") + " 条；经同义扩展命中 "
                + data.get("keyword_expanded_hits") + " 条，语义召回 " + data.get("semantic_hits") + " 条，重排后返回 " + items.size() + " 条。";
        List<String> lines = new ArrayList<>();
        lines.add("【结论】在" + scope + "范围内检索到 " + items.size() + " 条相关检查标准。");
        lines.add("【检索过程】" + hitNote);
        lines.add("【标准条款】");
        int i = 1;
        for (Map<String, Object> it : items) {
            String match = s(it.get("match"));
            String tag = switch (match == null ? "" : match) {
                case "hybrid" -> "关键词+语义";
                case "keyword" -> "关键词";
                case "semantic" -> "语义召回";
                default -> match;
            };
            lines.add(i + ". 第" + it.get("seq") + "条《" + it.get("inspect_part") + "》（" + it.get("equipment_type") + " · "
                    + it.get("equipment_name") + " · " + it.get("inspect_major") + " · 周期 " + it.get("cycle") + "，" + tag + "）："
                    + flat(s(it.get("standard_text")), 260));
            i++;
        }
        return PlanResult.of("standard_search", String.join("\n", lines));
    }

    // ================================================================== 工单链路
    private PlanResult handleWorkOrder(String message, String device, RunTool runTool) {
        if (device == null) {
            return PlanResult.of("work_order_draft",
                    "【需要澄清】请先提供设备位号或名称（如 SL8、CD11、BM11），我再为您查询标准并生成工单草稿。", "clarify");
        }
        // 第 1 步：查设备
        ToolResult r1 = runTool.run("queryDevice", map("query", device));
        if (!r1.ok()) return PlanResult.of("work_order_draft", "设备查询失败：" + r1.error(), "error");
        if (!Boolean.TRUE.equals(r1.data().get("found"))) {
            return PlanResult.of("work_order_draft",
                    "【需要澄清】设备台账中没有找到「" + device + "」，无法生成工单草稿。请确认设备位号是否正确。", "clarify");
        }
        List<Map<String, Object>> devItems = list(r1.data().get("items"));
        if (Boolean.TRUE.equals(r1.data().get("ambiguous")) && devItems.size() > 1) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < Math.min(4, devItems.size()); i++) {
                names.add(devItems.get(i).get("name") + "(" + devItems.get(i).get("code") + ")");
            }
            return PlanResult.of("work_order_draft",
                    "【需要澄清】「" + device + "」对应多条设备记录：" + String.join("、", names) + "。请提供完整位号。", "clarify");
        }
        Map<String, Object> dev = devItems.get(0);
        String devName = s(dev.get("name"));
        String eqType = s(dev.get("type_norm"));
        String major = detectMajor(message);
        String keyword = extractKeyword(message, devName);

        // 第 2 步：查标准
        Map<String, Object> stdArgs = new LinkedHashMap<>();
        stdArgs.put("keyword", keyword);
        stdArgs.put("equipment_type", eqType);
        stdArgs.put("major", major);
        stdArgs.put("equipment_name", devName);
        stdArgs.put("top_k", 3);
        ToolResult r2 = runTool.run("searchStandard", stdArgs);
        Map<String, Object> stdData = r2.ok() ? r2.data() : Map.of();
        List<Map<String, Object>> stdItems = list(stdData.get("items"));

        // 第 3 步：查历史工单
        Map<String, Object> orderArgs = new LinkedHashMap<>();
        orderArgs.put("device_name", devName);
        orderArgs.put("fault_desc", keyword);
        orderArgs.put("top_k", 3);
        ToolResult r3 = runTool.run("findSimilarOrders", orderArgs);
        Map<String, Object> orderData = r3.ok() ? r3.data() : Map.of();
        List<Map<String, Object>> orderItems = list(orderData.get("items"));

        // 第 4 步：生成草稿
        Map<String, Object> draftArgs = new LinkedHashMap<>();
        draftArgs.put("device_name", devName);
        draftArgs.put("content", message);
        ToolResult r4 = runTool.run("draftWorkOrder", draftArgs);
        Map<String, Object> draft = null;
        String draftError = null;
        if (r4.ok()) draft = mapOf(r4.data().get("draft"));
        else draftError = r4.error();

        List<String> lines = new ArrayList<>();
        String statusLine = "【结论】" + devName + " 为" + eqType + "（位号 " + dev.get("code") + "，" + dev.get("status_text") + "）。";
        if (draft != null) {
            String ownerText = draft.get("suggested_owner") != null
                    ? draft.get("suggested_owner") + "（工号 " + draft.get("owner_no") + "）" : "待定";
            statusLine += "针对“" + keyword + "”问题，建议按" + draft.get("repair_level") + "级起修、" + draft.get("maintenance_level")
                    + "级维修处理，建议负责人：" + ownerText + "。";
        }
        lines.add(statusLine);
        lines.add("【判定依据】");
        lines.add("1. 设备台账：" + devName + "（位号 " + dev.get("code") + "）属于" + eqType + "，状态" + dev.get("status_text")
                + "，厂家 " + orDash(dev.get("manufacturer")) + "，投用日期 " + orDash(dev.get("commissioned_date")) + "。");

        if (!stdItems.isEmpty()) {
            Map<String, Object> top = stdItems.get(0);
            int directHits = num(stdData.getOrDefault("keyword_direct_hits", 0)).intValue();
            String stdLine;
            if (directHits == 0) {
                stdLine = "2. 检查标准：关键词「" + keyword + "」在标准库直接命中 0 条；经同义扩展与语义召回，最相关的是第" + top.get("seq") + "条《" + top.get("inspect_part") + "》";
            } else {
                stdLine = "2. 检查标准：第" + top.get("seq") + "条《" + top.get("inspect_part") + "》（直接命中 " + directHits + " 条中排名第一）";
            }
            stdLine += "（适用 " + top.get("equipment_type") + "，" + top.get("inspect_major") + "专业，检查周期 " + top.get("cycle") + "）："
                    + flat(s(top.get("standard_text")), 180);
            lines.add(stdLine);
        } else {
            lines.add("2. 检查标准：未在" + eqType + "标准库中检索到与「" + keyword + "」相关的条款。");
        }

        if (r3.ok()) {
            if (!orderItems.isEmpty()) {
                lines.add("3. 历史工单：全库含「" + orderData.getOrDefault("corpus_keyword", "") + "」工单 " + orderData.getOrDefault("corpus_hit_count", 0)
                        + " 条，" + devName + " 命中 " + orderData.getOrDefault("matched_count", 0) + " 条（该设备 2026-10 至 2026-11 共 "
                        + orderData.getOrDefault("device_order_count", 0) + " 条工单）：");
                for (int i = 0; i < Math.min(3, orderItems.size()); i++) {
                    Map<String, Object> o = orderItems.get(i);
                    lines.add("   - " + o.get("start_time") + " " + flat(s(o.get("project_name")), 46) + "（部位：" + orDash(o.get("part_name"))
                            + "；负责人：" + orDash(o.get("owner_name")) + "；起修" + orDash(o.get("repair_level")) + "级/维修"
                            + orDash(o.get("maintenance_level")) + "级）");
                }
                List<Map<String, Object>> ranking = list(orderData.get("owner_ranking"));
                if (ranking.size() > 1) {
                    List<String> rankTexts = new ArrayList<>();
                    for (int i = 0; i < Math.min(3, ranking.size()); i++) {
                        Map<String, Object> r = ranking.get(i);
                        rankTexts.add(r.get("name") + "(相关" + r.get("matched_count") + "条/设备累计" + r.get("device_order_count") + "条)");
                    }
                    lines.add("   - 负责人排序：" + String.join("、", rankTexts) + "；起修/维修等级众数为 "
                            + orDash(orderData.get("repair_level_mode")) + "/" + orDash(orderData.get("maintenance_level_mode")) + "。");
                }
            } else {
                lines.add("3. 历史工单：" + devName + " 暂无与「" + keyword + "」匹配的历史工单。");
            }
        } else {
            lines.add("3. 历史工单：查询失败，未能给出历史依据。");
        }

        if (draft != null) {
            lines.add("【工单草稿】草稿号 {draft_no}（尚未落库，需人工确认）");
            lines.add("- 设备：" + draft.get("device_name") + "（" + draft.get("device_code") + "）｜部位：" + draft.get("part_name")
                    + "｜检修项目：" + flat(s(draft.get("project_name")), 60));
            lines.add("- 起修等级：" + draft.get("repair_level") + "｜维修等级：" + draft.get("maintenance_level") + "｜建议负责人："
                    + (draft.get("suggested_owner") != null ? draft.get("suggested_owner") : "待定") + "（" + orDash(draft.get("owner_no")) + "）");
            lines.add("【说明】检修建议仅供辅助决策，是否立即停机请现场按安全规程执行；请班组长确认后才会写入工单库。");
        } else {
            lines.add("【工单草稿】生成失败：" + (draftError != null ? draftError : "未知原因"));
        }
        return new PlanResult("work_order_draft", String.join("\n", lines), "ok", draft);
    }

    private PlanResult clarify() {
        String answer = "【需要更多信息】我可以帮您处理港口设备检修相关问题：\n"
                + "1. 设备台账查询：例如“SL8 是什么设备？”\n"
                + "2. 检查标准检索：例如“装船机 电气 保护开关的检查标准是什么？”\n"
                + "3. 故障统计分析：例如“2026年10月到11月 各故障级别的故障次数和停机时长？”\n"
                + "4. 备件查询：例如“限位开关备件价格是多少？”\n"
                + "5. 检修建议与工单草稿：例如“SL8 接力尾车北侧下方堵料开关缺失，只剩南侧了，要停机处理吗？”\n"
                + "请补充设备位号（如 SL8、CD11、BM11）和具体现象。";
        return PlanResult.of("clarify", answer, "clarify");
    }

    // ================================================================== 小工具
    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object v) {
        if (v instanceof List<?> l) return (List<Map<String, Object>>) l;
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object v) {
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
    }

    private static String s(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String orDash(Object v) {
        if (v == null) return "—";
        String s = String.valueOf(v);
        return s.isEmpty() ? "—" : s;
    }

    private static Number num(Object v) {
        if (v instanceof Number n) return n;
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (Exception e) {
            return 0;
        }
    }

    private static String fmtNum(double v) {
        return String.valueOf(v);
    }

    private static double round(double v, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(v * factor) / factor;
    }

    private static String flat(String text, int limit) {
        String t = MULTI_SPACE.matcher(text == null ? "" : text).replaceAll(" ").strip();
        return t.length() <= limit ? t : t.substring(0, limit) + "…";
    }

    private static String cut(String s, int limit) {
        if (s == null) return "";
        return s.length() <= limit ? s : s.substring(0, limit);
    }

    @SuppressWarnings("unused")
    private static Set<String> unusedSet() {
        return Set.of();
    }
}