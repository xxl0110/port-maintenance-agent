package com.porthub.maintenance;

import com.porthub.maintenance.retrieval.HashEmbedder;
import com.porthub.maintenance.retrieval.Synonyms;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SynonymsTest {
    @Test
    void deviceCodesExtracted() {
        assertEquals(List.of("SL8"), Synonyms.extractDeviceCodes("SL8 接力尾车堵料开关缺失"));
        assertEquals(List.of("SL8", "SL999"), Synonyms.extractDeviceCodes("对比 sl8 和 SL999 的堵料开关"));
        assertTrue(Synonyms.extractDeviceCodes("装船机 电气 保护开关").isEmpty());
    }

    @Test
    void termsAndQueryTextMatchPython() {
        List<String> terms = Synonyms.extractTerms("堵料开关");
        assertEquals(List.of("堵料", "防堵", "料位", "料流", "堵塞", "堵煤", "积煤", "堵料开关", "料位开关", "堵料检测",
                "防堵开关", "开关", "保护开关", "限位开关", "急停开关", "拉绳开关", "跑偏开关", "保护开关有效性检查", "开关线路",
                "堵料开", "料开关", "料开"), terms);
        assertEquals("堵料开关 防堵 料位 料流 堵塞 堵煤 积煤 料位开关 堵料检测 防堵开关 保护开关 限位开关 急停开关 拉绳开关 跑偏开关 保护开关有效性检查 开关线路",
                Synonyms.buildQueryText("堵料开关"));
        assertEquals(List.of("开关", "保护开关", "限位开关", "急停开关", "拉绳开关", "跑偏开关", "保护开", "护开关", "保护", "护开"),
                Synonyms.extractTerms("保护开关"));
    }

    @Test
    void hashEmbeddingMatchesPythonHashEmbedder() {
        HashEmbedder embedder = new HashEmbedder();
        // 与 Python app/retrieval/embedder.py 相同的输入，余弦应为 0.323901
        String doc = "装船机 SL7 保护开关有效性检查 电气 1、外观清洁、安装牢固，接线固定良好、无明显摩擦；\n2、报警正常，保护动作正常可靠。";
        float[] q = embedder.embedQuery("堵料开关");
        float[] d = embedder.embedText(doc);
        double norm = 0;
        for (float v : q) norm += v * v;
        assertEquals(1.0, Math.sqrt(norm), 1e-5);
        assertEquals(0.3239, HashEmbedder.cosine(d, q), 5e-4);
    }
}