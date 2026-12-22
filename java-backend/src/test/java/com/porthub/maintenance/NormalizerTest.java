package com.porthub.maintenance;

import com.porthub.maintenance.normalize.Normalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class NormalizerTest {
    @Test
    void equipmentTypeNormalizedFromCode() {
        assertEquals("装船机", Normalizer.normalizeEquipmentType("HH00-SC00-ZC00-030-01", "未知"));
        assertEquals("翻车机", Normalizer.normalizeEquipmentType("HH00-SC00-CD00-010-01", null));
        assertEquals("皮带机", Normalizer.normalizeEquipmentType("HH00-SC00-PDJ0-010-01", null));
        assertEquals("取料机", Normalizer.normalizeEquipmentType(null, "QL 取料机"));
        assertEquals("其他", Normalizer.normalizeEquipmentType(null, "斗轮机"));
    }

    @Test
    void unitNormalized() {
        assertEquals("件", Normalizer.normalizeUnit("个"));
        assertEquals("件", Normalizer.normalizeUnit("EA"));
        assertEquals("件", Normalizer.normalizeUnit("pc"));
        assertEquals("米", Normalizer.normalizeUnit("M"));
        assertEquals("千克", Normalizer.normalizeUnit("KG"));
        assertNull(Normalizer.normalizeUnit("  "));
    }

    @Test
    void ownerAndLevel() {
        assertArrayEquals(new String[]{"张三", "20000001"}, Normalizer.parseOwner("张三(20000001)"));
        assertArrayEquals(new String[]{"张三", "20000001"}, Normalizer.parseOwner("张三（20000001）"));
        assertArrayEquals(new String[]{"张三", null}, Normalizer.parseOwner("张三"));
        assertEquals("Ⅰ", Normalizer.normalizeLevel("Ⅰ级"));
        assertEquals("Ⅱ", Normalizer.normalizeLevel("II"));
        assertEquals("Ⅲ", Normalizer.normalizeLevel("三级"));
        assertNull(Normalizer.normalizeLevel("特级"));
    }

    @Test
    void phoneMasked() {
        assertEquals("138****5678", Normalizer.maskPhone("13812345678"));
    }
}