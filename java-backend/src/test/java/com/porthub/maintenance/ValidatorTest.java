package com.porthub.maintenance;

import com.porthub.maintenance.agent.Validator;
import com.porthub.maintenance.domain.Equipment;
import com.porthub.maintenance.repo.DataRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ValidatorTest {
    private DataRepository repo;
    private Validator validator;

    @BeforeEach
    void setUp() {
        repo = mock(DataRepository.class);
        validator = new Validator(repo);
        when(repo.equipmentNames()).thenReturn(List.of("SL8", "CD11"));
        when(repo.equipmentCodes()).thenReturn(List.of("HH00-SC00-ZC00-030-01"));
        Equipment sl8 = new Equipment(1, "src", "SL8", "HH00-SC00-ZC00-030-01",
                "装船机", "装船机", "新港船厂", "2012-12-01", "1");
        when(repo.equipmentByName("SL8")).thenReturn(List.of(sl8));
        when(repo.findEquipmentByName("SL8")).thenReturn(Optional.of(sl8));
    }

    @Test
    void unknownCodesFiltered() {
        assertEquals(List.of("SL999"), validator.findUnknownDeviceCodes("SL8 的堵料开关异常，SL999 未知"));
        assertTrue(validator.findUnknownDeviceCodes("全部正常").isEmpty());
    }

    @Test
    void citationsValidatedAgainstDatabase() {
        when(repo.standardSeqExists(588)).thenReturn(true);
        when(repo.orderExistsOnDate("SL8", "2026-10-27")).thenReturn(true);
        when(repo.materialCodeExists("10131606")).thenReturn(true);
        List<Map<String, Object>> citations = List.of(
                Map.of("type", "standard", "id", 588),
                Map.of("type", "standard", "id", 9999),
                Map.of("type", "device", "id", "SL8"),
                Map.of("type", "order", "id", "SL8@2026-10-27"),
                Map.of("type", "spare", "id", "10131606"),
                Map.of("type", "stat", "id", "04"));
        Validator.CitationValidation cv = validator.validateCitations(citations);
        assertEquals(5, cv.clean().size());
        assertEquals(List.of("引用校验失败：standard#9999 在库中不存在"), cv.issues());
    }

    @Test
    void draftChecked() {
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("device_name", "SL8");
        draft.put("device_code", "HH00-SC00-ZC00-030-01");
        draft.put("repair_level", "Ⅲ");
        draft.put("maintenance_level", "Ⅱ");
        draft.put("part_name", "接力尾车机构");
        draft.put("project_name", "堵料开关检修");
        draft.put("suggested_owner", "张工");
        when(repo.findStaffByName("张工")).thenReturn(Optional.empty());
        when(repo.ownerExistsInOrders("张工")).thenReturn(true);
        assertTrue(validator.validateDraft(draft).isEmpty());

        draft.put("suggested_owner", "不存在的人");
        draft.put("repair_level", "Ⅳ");
        draft.put("part_name", "");
        List<String> issues = validator.validateDraft(draft);
        assertEquals(3, issues.size());
        assertTrue(issues.contains("起修等级非法：Ⅳ"));
        assertTrue(issues.contains("缺少部位名称"));
        assertTrue(issues.stream().anyMatch(s -> s.contains("负责人「不存在的人」")));
    }

    @Test
    void draftUnknownDeviceRejected() {
        when(repo.equipmentByName("SL999")).thenReturn(List.of());
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("device_name", "SL999");
        draft.put("repair_level", "Ⅲ");
        draft.put("maintenance_level", "Ⅱ");
        draft.put("part_name", "部位");
        draft.put("project_name", "项目");
        assertFalse(validator.validateDraft(draft).isEmpty());
    }
}