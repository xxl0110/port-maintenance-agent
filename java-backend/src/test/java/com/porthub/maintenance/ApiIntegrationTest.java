package com.porthub.maintenance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 端到端集成测试：真实 MySQL + Redis（随机端口启动），覆盖 6 类问题、权限、幂等、轨迹与草稿。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiIntegrationTest {
    private static final Pattern ORDER_NO = Pattern.compile("^WO-\\d{8}-[0-9A-F]{4}$");
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE = new ParameterizedTypeReference<>() {};

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectProvider<StringRedisTemplate> redisProvider;

    private ResponseEntity<Map<String, Object>> post(String path, Map<String, Object> body) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body), MAP_TYPE);
    }

    private ResponseEntity<Map<String, Object>> get(String path) {
        return rest.exchange(path, HttpMethod.GET, null, MAP_TYPE);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> m, String key) {
        return (Map<String, Object>) m.get(key);
    }

    private static Map<String, Object> chatBody(String message, String sessionId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("session_id", sessionId);
        body.put("role", "点检员");
        return body;
    }

    @Test
    void fullBusinessFlow() {
        String prefix = "java-it-";
        cleanup(prefix, List.of());
        String draftId = null;
        try {
            // 健康检查
            Map<String, Object> health = get("/api/health").getBody();
            assertNotNull(health);
            assertEquals(true, health.get("mysql"));
            assertEquals(611, health.get("vector_index_size"));
            assertEquals("hash-ngram", health.get("embedding_backend"));
            assertEquals(false, health.get("llm_enabled"));

            // 工单草稿四步链路
            ResponseEntity<Map<String, Object>> chatResp = post("/api/chat", chatBody(
                    "SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？", prefix + "main"));
            assertEquals(HttpStatus.OK, chatResp.getStatusCode());
            Map<String, Object> chat = chatResp.getBody();
            assertEquals("work_order_draft", chat.get("intent"));
            assertEquals("fallback", chat.get("mode"));
            assertEquals(List.of("queryDevice", "searchStandard", "findSimilarOrders", "draftWorkOrder"),
                    list(chat, "steps").stream().map(s -> s.get("tool")).toList());
            List<Map<String, Object>> citations = list(chat, "citations");
            assertTrue(citations.stream().anyMatch(c -> "device".equals(c.get("type")) && "SL8".equals(c.get("id"))));
            assertTrue(citations.stream().anyMatch(c -> "standard".equals(c.get("type")) && Integer.valueOf(588).equals(c.get("id"))));
            assertTrue(citations.stream().anyMatch(c -> "order".equals(c.get("type")) && "SL8@2026-10-27".equals(c.get("id"))));
            Map<String, Object> draft = map(chat, "draft");
            assertNotNull(draft);
            draftId = String.valueOf(draft.get("draft_id"));
            assertEquals("SL8", draft.get("device_name"));
            assertEquals("接力尾车机构", draft.get("part_name"));
            assertEquals("Ⅲ", draft.get("repair_level"));
            assertEquals("Ⅱ", draft.get("maintenance_level"));
            assertNotNull(draft.get("suggested_owner"));
            assertNotNull(draft.get("owner_no"));
            assertEquals(true, map(chat, "validation").get("passed"));
            String answer = String.valueOf(chat.get("answer"));
            assertTrue(answer.contains("全库含「堵料」工单 25 条"));
            assertTrue(answer.contains("SL8 命中 2 条"));
            assertTrue(answer.contains("138"));

            // 角色权限：点检员 403
            Map<String, Object> confirmDenied = new LinkedHashMap<>();
            confirmDenied.put("draft_id", draftId);
            confirmDenied.put("confirmed_by", "张点检");
            confirmDenied.put("role", "点检员");
            ResponseEntity<Map<String, Object>> denied = post("/api/work-orders/confirm", confirmDenied);
            assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
            assertTrue(String.valueOf(denied.getBody().get("detail")).contains("仅班组长或管理员"));

            // 班组长确认 + 幂等
            Map<String, Object> confirm = new LinkedHashMap<>();
            confirm.put("draft_id", draftId);
            confirm.put("confirmed_by", "李组长");
            confirm.put("role", "班组长");
            ResponseEntity<Map<String, Object>> okResp = post("/api/work-orders/confirm", confirm);
            assertEquals(HttpStatus.OK, okResp.getStatusCode());
            Map<String, Object> order = okResp.getBody();
            assertTrue(ORDER_NO.matcher(String.valueOf(order.get("order_no"))).matches());
            assertEquals("CONFIRMED", order.get("status"));
            assertEquals("AGENT", order.get("source"));
            assertEquals("李组长", order.get("confirmed_by"));
            ResponseEntity<Map<String, Object>> againResp = post("/api/work-orders/confirm", confirm);
            assertEquals(HttpStatus.OK, againResp.getStatusCode());
            assertEquals(order.get("id"), againResp.getBody().get("id"));
            assertEquals(order.get("order_no"), againResp.getBody().get("order_no"));

            Map<String, Object> draftAfter = get("/api/drafts/" + draftId).getBody();
            assertEquals("CONFIRMED", draftAfter.get("status"));
            assertEquals(order.get("order_no"), draftAfter.get("order_no"));

            Map<String, Object> detail = get("/api/work-orders/" + order.get("id")).getBody();
            assertEquals(order.get("order_no"), detail.get("order_no"));
            assertEquals(HttpStatus.NOT_FOUND, get("/api/work-orders/999999").getStatusCode());

            // 调用轨迹
            Map<String, Object> trace = get("/api/traces/" + chat.get("trace_id")).getBody();
            assertNotNull(trace);
            assertEquals("work_order_draft", trace.get("intent"));
            assertEquals(4, list(trace, "steps").size());
            assertNotNull(trace.get("draft"));
            assertEquals(HttpStatus.NOT_FOUND, get("/api/traces/not-exist").getStatusCode());

            // 标准检索
            Map<String, Object> std = post("/api/chat", chatBody("装船机 电气 保护开关的检查标准是什么？", prefix + "std")).getBody();
            assertEquals("standard_search", std.get("intent"));
            List<Object> stdIds = list(std, "citations").stream().map(c -> c.get("id")).toList();
            assertEquals(List.of(588, 570, 561), stdIds.subList(0, 3));
            assertTrue(String.valueOf(std.get("answer")).contains("直接命中 74 条"));
            assertNull(std.get("draft"));

            // 备件查询
            Map<String, Object> spare = post("/api/chat", chatBody("限位开关备件价格是多少？", prefix + "spare")).getBody();
            assertEquals("spare_query", spare.get("intent"));
            assertEquals("限位开关", list(spare, "steps").get(0).get("args") instanceof Map<?, ?> m ? m.get("keyword") : null);
            String spareAnswer = String.valueOf(spare.get("answer"));
            assertTrue(spareAnswer.contains("10131606"));
            assertTrue(spareAnswer.contains("565.82"));
            assertTrue(spareAnswer.contains("相关的物料共 3 种"));

            // 故障统计
            Map<String, Object> stat = post("/api/chat", chatBody("2026年10月到11月 各故障级别的故障次数和停机时长？", prefix + "stat")).getBody();
            assertEquals("fault_analysis", stat.get("intent"));
            String statAnswer = String.valueOf(stat.get("answer"));
            assertTrue(statAnswer.contains("119 次"));
            assertTrue(statAnswer.contains("114.84 小时"));
            assertTrue(statAnswer.contains("平均 7.88 小时/次"));
            assertTrue(statAnswer.contains("31.5 倍"));

            // 设备台账
            Map<String, Object> dev = post("/api/chat", chatBody("SL8 是什么设备？", prefix + "dev")).getBody();
            assertEquals("device_query", dev.get("intent"));
            String devAnswer = String.valueOf(dev.get("answer"));
            assertTrue(devAnswer.contains("装船机"));
            assertTrue(devAnswer.contains("HH00-SC00-ZC00-030-01"));
            assertTrue(devAnswer.contains("新港船厂"));
            assertTrue(devAnswer.contains("2012-12-01"));

            // 未知设备澄清，不生成草稿、校验仍通过
            Map<String, Object> unk = post("/api/chat", chatBody("SL999 堵料开关缺失怎么办", prefix + "unk")).getBody();
            assertEquals("clarify", unk.get("status"));
            assertNull(unk.get("draft"));
            assertEquals(true, map(unk, "validation").get("passed"));
            assertTrue(String.valueOf(unk.get("answer")).contains("没有找到「SL999」"));

            // 入参校验
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, post("/api/chat", Map.of("message", "   ")).getStatusCode());
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, post("/api/work-orders/confirm", Map.of("confirmed_by", "x")).getStatusCode());

            // 设备联想
            ResponseEntity<List<Map<String, Object>>> devs = rest.exchange("/api/devices/search?q=SL8&limit=10", HttpMethod.GET, null,
                    new ParameterizedTypeReference<>() {});
            assertEquals(HttpStatus.OK, devs.getStatusCode());
            assertTrue(devs.getBody().stream().anyMatch(d -> "SL8".equals(d.get("name")) && "装船机".equals(d.get("type_norm"))));
        } finally {
            cleanup(prefix, draftId == null ? List.of() : List.of(draftId));
        }
    }

    private void cleanup(String prefix, List<String> draftIds) {
        jdbc.update("DELETE FROM work_order WHERE session_id LIKE ?", prefix + "%");
        jdbc.update("DELETE FROM agent_trace WHERE session_id LIKE ?", prefix + "%");
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis != null) {
            List<String> keys = new ArrayList<>();
            for (String suffix : List.of("main", "std", "spare", "stat", "dev", "unk")) {
                keys.add("pma:history:" + prefix + suffix);
            }
            for (String id : draftIds) keys.add("pma:draft:" + id);
            redis.delete(keys);
        }
    }
}