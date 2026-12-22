package com.porthub.maintenance.repo;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.porthub.maintenance.domain.CheckStandard;
import com.porthub.maintenance.domain.Equipment;
import com.porthub.maintenance.domain.FaultStat;
import com.porthub.maintenance.domain.MaintenanceOrder;
import com.porthub.maintenance.domain.SparePart;
import com.porthub.maintenance.domain.Staff;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class DataRepository {
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public DataRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    // ------------------------------------------------------------------ 设备台账
    private static final RowMapper<Equipment> EQUIPMENT = (rs, i) -> new Equipment(
            rs.getLong("id"), rs.getString("source_id"), rs.getString("name"), rs.getString("code"),
            rs.getString("type_raw"), rs.getString("type_norm"), rs.getString("manufacturer"),
            rs.getString("commissioned_date"), rs.getString("status"));

    public List<Equipment> allEquipment() {
        return jdbc.query("SELECT id,source_id,name,code,type_raw,type_norm,manufacturer,commissioned_date,status FROM equipment ORDER BY id", EQUIPMENT);
    }

    public List<Equipment> equipmentByName(String name) {
        return jdbc.query("SELECT id,source_id,name,code,type_raw,type_norm,manufacturer,commissioned_date,status FROM equipment WHERE LOWER(name)=LOWER(?)", EQUIPMENT, name);
    }

    public List<Equipment> equipmentByCode(String code) {
        return jdbc.query("SELECT id,source_id,name,code,type_raw,type_norm,manufacturer,commissioned_date,status FROM equipment WHERE LOWER(code)=LOWER(?)", EQUIPMENT, code);
    }

    public Optional<Equipment> findEquipmentByName(String name) {
        return first(equipmentByName(name));
    }

    public Optional<Equipment> findEquipmentByCode(String code) {
        return first(equipmentByCode(code));
    }

    public List<Equipment> searchEquipment(String q, int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return jdbc.query("SELECT id,source_id,name,code,type_raw,type_norm,manufacturer,commissioned_date,status FROM equipment WHERE name LIKE ? OR code LIKE ? ORDER BY name LIMIT ?", EQUIPMENT, like, like, limit);
    }

    public List<Equipment> equipmentByType(String type, int limit) {
        return jdbc.query("SELECT id,source_id,name,code,type_raw,type_norm,manufacturer,commissioned_date,status FROM equipment WHERE type_norm=? LIMIT ?", EQUIPMENT, type, limit);
    }

    public List<String> equipmentNames() {
        return jdbc.queryForList("SELECT DISTINCT name FROM equipment WHERE name IS NOT NULL", String.class);
    }

    public List<String> equipmentCodes() {
        return jdbc.queryForList("SELECT code FROM equipment WHERE code IS NOT NULL", String.class);
    }

    // ------------------------------------------------------------------ 检查标准
    private static final RowMapper<CheckStandard> STANDARD = (rs, i) -> new CheckStandard(
            rs.getLong("id"), rs.getInt("seq"), rs.getString("equipment_type"), rs.getString("equipment_name"),
            rs.getString("inspect_part"), rs.getString("inspect_item"), rs.getString("standard_text"),
            rs.getString("inspect_major"), rs.getString("cycle_value"), rs.getString("cycle_unit"));

    public List<CheckStandard> allStandards() {
        return jdbc.query("SELECT id,seq,equipment_type,equipment_name,inspect_part,inspect_item,standard_text,inspect_major,cycle_value,cycle_unit FROM check_standard ORDER BY seq", STANDARD);
    }

    public boolean standardSeqExists(int seq) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM check_standard WHERE seq=?", Long.class, seq);
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ 历史维修工单
    private static final RowMapper<MaintenanceOrder> ORDER = (rs, i) -> {
        Timestamp ts = rs.getTimestamp("start_time");
        return new MaintenanceOrder(
                rs.getLong("id"), ts == null ? null : ts.toLocalDateTime(), rs.getString("device_name"),
                rs.getString("project_name"), rs.getString("owner_name"), rs.getString("owner_no"),
                rs.getString("part_name"), rs.getString("content"), rs.getString("repair_level"),
                rs.getString("maintenance_level"), rs.getString("flow"), rs.getString("major"));
    };

    public List<MaintenanceOrder> ordersByDevice(String deviceName) {
        return jdbc.query("SELECT id,start_time,device_name,project_name,owner_name,owner_no,part_name,content,repair_level,maintenance_level,flow,major FROM maintenance_order WHERE device_name=?", ORDER, deviceName);
    }

    public long countOrdersContaining(String keyword) {
        String like = "%" + keyword + "%";
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM maintenance_order WHERE content LIKE ? OR project_name LIKE ? OR part_name LIKE ?",
                Long.class, like, like, like);
        return n == null ? 0 : n;
    }

    public boolean orderExistsOnDate(String deviceName, String day) {
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM maintenance_order WHERE device_name=? AND DATE(start_time)=?",
                Long.class, deviceName, day);
        return n != null && n > 0;
    }

    public boolean ownerExistsInOrders(String owner) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM maintenance_order WHERE owner_name=?", Long.class, owner);
        return n != null && n > 0;
    }

    public String firstOwnerNo(String owner) {
        List<String> list = jdbc.queryForList(
                "SELECT owner_no FROM maintenance_order WHERE owner_name=? AND owner_no IS NOT NULL AND owner_no<>'' LIMIT 1",
                String.class, owner);
        return list.isEmpty() ? null : list.get(0);
    }

    // ------------------------------------------------------------------ 备件
    private static final RowMapper<SparePart> SPARE = (rs, i) -> {
        Timestamp ts = rs.getTimestamp("biz_time");
        return new SparePart(
                rs.getLong("id"), rs.getString("material_code"), rs.getString("material_name"),
                rs.getString("category_name"), rs.getString("unit_raw"), rs.getString("unit_norm"),
                rs.getBigDecimal("internal_price"), rs.getBigDecimal("outbound_qty"),
                ts == null ? null : ts.toLocalDateTime());
    };

    public List<SparePart> allSpareParts() {
        return jdbc.query("SELECT id,material_code,material_name,category_name,unit_raw,unit_norm,internal_price,outbound_qty,biz_time FROM spare_part", SPARE);
    }

    public boolean materialCodeExists(String code) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM spare_part WHERE material_code=?", Long.class, code);
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ 人员
    public Optional<Staff> findStaffByName(String name) {
        List<Staff> list = jdbc.query(
                "SELECT id,user_id,name,login_name FROM staff WHERE name=? LIMIT 1",
                (rs, i) -> new Staff(rs.getLong("id"), rs.getString("user_id"), rs.getString("name"), rs.getString("login_name")),
                name);
        return first(list);
    }

    // ------------------------------------------------------------------ 故障统计
    public List<FaultStat> allFaultStats() {
        return jdbc.query(
                "SELECT id,month,equipment_type,fault_level,fault_count,fault_hours FROM fault_stat",
                (rs, i) -> new FaultStat(
                        rs.getLong("id"), rs.getString("month"), rs.getString("equipment_type"),
                        rs.getString("fault_level"), (Integer) rs.getObject("fault_count"), rs.getBigDecimal("fault_hours")));
    }

    // ------------------------------------------------------------------ 工单表
    private static final String WORK_ORDER_COLS =
            "id,order_no,device_name,device_code,part_name,project_name,content,repair_level,maintenance_level," +
            "suggested_owner,owner_no,status,source,session_id,trace_id,created_by,confirmed_by,confirmed_at,created_at";

    private Map<String, Object> workOrderMap(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("order_no", rs.getString("order_no"));
        m.put("device_name", rs.getString("device_name"));
        m.put("device_code", rs.getString("device_code"));
        m.put("part_name", rs.getString("part_name"));
        m.put("project_name", rs.getString("project_name"));
        m.put("content", rs.getString("content"));
        m.put("repair_level", rs.getString("repair_level"));
        m.put("maintenance_level", rs.getString("maintenance_level"));
        m.put("suggested_owner", rs.getString("suggested_owner"));
        m.put("owner_no", rs.getString("owner_no"));
        m.put("status", rs.getString("status"));
        m.put("source", rs.getString("source"));
        m.put("session_id", rs.getString("session_id"));
        m.put("trace_id", rs.getString("trace_id"));
        m.put("created_by", rs.getString("created_by"));
        m.put("confirmed_by", rs.getString("confirmed_by"));
        m.put("confirmed_at", formatIso(rs.getTimestamp("confirmed_at")));
        m.put("created_at", formatIso(rs.getTimestamp("created_at")));
        return m;
    }

    private static String formatIso(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().format(ISO);
    }

    public synchronized long insertWorkOrder(Map<String, Object> f) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        String sql = "INSERT INTO work_order (order_no,device_name,device_code,part_name,project_name,content,repair_level," +
                "maintenance_level,suggested_owner,owner_no,status,source,session_id,trace_id,created_by,confirmed_by,confirmed_at,created_at) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        LocalDateTime now = LocalDateTime.now();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, str(f.get("order_no")));
            ps.setString(2, str(f.get("device_name")));
            ps.setString(3, str(f.get("device_code")));
            ps.setString(4, str(f.get("part_name")));
            ps.setString(5, str(f.get("project_name")));
            ps.setString(6, str(f.get("content")));
            ps.setString(7, str(f.get("repair_level")));
            ps.setString(8, str(f.get("maintenance_level")));
            ps.setString(9, str(f.get("suggested_owner")));
            ps.setString(10, str(f.get("owner_no")));
            ps.setString(11, str(f.getOrDefault("status", "CONFIRMED")));
            ps.setString(12, str(f.getOrDefault("source", "AGENT")));
            ps.setString(13, str(f.get("session_id")));
            ps.setString(14, str(f.get("trace_id")));
            ps.setString(15, str(f.get("created_by")));
            ps.setString(16, str(f.get("confirmed_by")));
            ps.setTimestamp(17, Timestamp.valueOf(now));
            ps.setTimestamp(18, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? 0 : key.longValue();
    }

    public Optional<Map<String, Object>> findWorkOrderByOrderNo(String orderNo) {
        List<Map<String, Object>> list = jdbc.query(
                "SELECT " + WORK_ORDER_COLS + " FROM work_order WHERE order_no=? LIMIT 1",
                (rs, i) -> {
                    try {
                        return workOrderMap(rs);
                    } catch (java.sql.SQLException e) {
                        throw new RuntimeException(e);
                    }
                }, orderNo);
        return first(list);
    }

    public Optional<Map<String, Object>> findWorkOrderById(long id) {
        List<Map<String, Object>> list = jdbc.query(
                "SELECT " + WORK_ORDER_COLS + " FROM work_order WHERE id=? LIMIT 1",
                (rs, i) -> {
                    try {
                        return workOrderMap(rs);
                    } catch (java.sql.SQLException e) {
                        throw new RuntimeException(e);
                    }
                }, id);
        return first(list);
    }

    public boolean orderNoExists(String orderNo) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM work_order WHERE order_no=?", Long.class, orderNo);
        return n != null && n > 0;
    }

    public List<Map<String, Object>> listWorkOrders(String status, int limit, int offset) {
        String sql = "SELECT " + WORK_ORDER_COLS + " FROM work_order" + (status == null || status.isBlank() ? "" : " WHERE status=?")
                + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";
        RowMapper<Map<String, Object>> rm = (rs, i) -> {
            try {
                return workOrderMap(rs);
            } catch (java.sql.SQLException e) {
                throw new RuntimeException(e);
            }
        };
        if (status == null || status.isBlank()) return jdbc.query(sql, rm, limit, offset);
        return jdbc.query(sql, rm, status, limit, offset);
    }

    // ------------------------------------------------------------------ 轨迹表
    public void insertTrace(String traceId, String sessionId, String question, String intent, String answer,
                            String citationsJson, String stepsJson, String draftJson, String mode, String status, int elapsedMs) {
        jdbc.update(
                "INSERT INTO agent_trace (trace_id,session_id,question,intent,answer,citations,steps,draft,mode,status,elapsed_ms,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                traceId, sessionId, question, intent, answer, citationsJson, stepsJson, draftJson, mode, status, elapsedMs, Timestamp.valueOf(LocalDateTime.now()));
    }

    public Optional<Map<String, Object>> findTrace(String traceId) {
        List<Map<String, Object>> list = jdbc.query(
                "SELECT trace_id,session_id,question,intent,answer,citations,steps,draft,mode,status,elapsed_ms,created_at FROM agent_trace WHERE trace_id=? LIMIT 1",
                (rs, i) -> {
                    try {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("trace_id", rs.getString("trace_id"));
                        m.put("session_id", rs.getString("session_id"));
                        m.put("question", rs.getString("question"));
                        m.put("intent", rs.getString("intent"));
                        m.put("answer", rs.getString("answer"));
                        m.put("citations", parseJson(rs.getString("citations"), new TypeReference<List<Map<String, Object>>>() {}));
                        m.put("steps", parseJson(rs.getString("steps"), new TypeReference<List<Map<String, Object>>>() {}));
                        m.put("draft", parseJson(rs.getString("draft"), new TypeReference<Map<String, Object>>() {}));
                        m.put("mode", rs.getString("mode"));
                        m.put("status", rs.getString("status"));
                        m.put("elapsed_ms", rs.getObject("elapsed_ms"));
                        m.put("created_at", formatIso(rs.getTimestamp("created_at")));
                        return m;
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, traceId);
        return first(list);
    }

    private <T> T parseJson(String raw, TypeReference<T> type) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return mapper.readValue(raw, type);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 概览
    public long tableCount(String table) {
        List<String> allowed = List.of("equipment", "check_standard", "maintenance_order", "work_hour", "spare_part", "staff", "fault_stat", "work_order");
        if (!allowed.contains(table)) throw new IllegalArgumentException("非法表名");
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return n == null ? 0 : n;
    }

    public int testConnection() {
        Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
        return one == null ? 0 : one;
    }

    private static <T> Optional<T> first(List<T> list) {
        return list == null || list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    public static String formatBizTime(LocalDateTime dt) {
        return dt == null ? null : dt.format(MINUTE);
    }

    @SuppressWarnings("unused")
    private static void setNullableString(PreparedStatement ps, int idx, String value) throws java.sql.SQLException {
        if (value == null) ps.setNull(idx, Types.VARCHAR);
        else ps.setString(idx, value);
    }

    @SuppressWarnings("unused")
    private static BigDecimal toBigDecimal(Object v) {
        return v == null ? null : new BigDecimal(String.valueOf(v));
    }
}