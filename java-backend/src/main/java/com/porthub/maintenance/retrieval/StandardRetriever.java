package com.porthub.maintenance.retrieval;

import com.porthub.maintenance.domain.CheckStandard;
import com.porthub.maintenance.repo.DataRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 混合检索：关键词（同义扩展 + 字段加权）+ 向量召回（离线 HashEmbedder）+ 融合重排。 */
@Service
public class StandardRetriever {
    private static final double KEYWORD_WEIGHT = 0.50;
    private static final double VECTOR_WEIGHT = 0.50;
    private static final String[] FIELD_ORDER = {"part", "item", "text", "type", "major"};
    private static final double[] FIELD_WEIGHTS = {3.0, 3.0, 1.0, 1.0, 0.5};

    private final DataRepository repo;
    private final HashEmbedder embedder;
    private final Object lock = new Object();
    private volatile List<CheckStandard> rows;
    private volatile Map<Integer, float[]> vectors;

    public StandardRetriever(DataRepository repo, HashEmbedder embedder) {
        this.repo = repo;
        this.embedder = embedder;
    }

    public HashEmbedder embedder() {
        return embedder;
    }

    private void ensureLoaded() {
        if (rows != null && vectors != null) return;
        synchronized (lock) {
            if (rows != null && vectors != null) return;
            List<CheckStandard> all = repo.allStandards();
            Map<Integer, float[]> vecs = new HashMap<>(all.size() * 2);
            for (CheckStandard r : all) {
                vecs.put(r.seq(), embedder.embedText(documentText(r)));
            }
            this.rows = all;
            this.vectors = vecs;
        }
    }

    public int indexSize() {
        ensureLoaded();
        return rows.size();
    }

    public void refresh() {
        synchronized (lock) {
            rows = null;
            vectors = null;
        }
    }

    public static String documentText(CheckStandard std) {
        List<String> parts = new ArrayList<>();
        addIfPresent(parts, std.equipmentType());
        addIfPresent(parts, std.equipmentName());
        addIfPresent(parts, std.inspectPart());
        addIfPresent(parts, std.inspectItem());
        addIfPresent(parts, std.inspectMajor());
        addIfPresent(parts, std.standardText());
        return String.join(" ", parts);
    }

    private static void addIfPresent(List<String> parts, String s) {
        if (s != null && !s.isEmpty()) parts.add(s);
    }

    public Map<String, Object> search(String keyword, String equipmentType, String major, String equipmentName, int topK) {
        ensureLoaded();
        String q = keyword == null ? "" : keyword.trim();
        List<String> terms = Synonyms.extractTerms(q);
        List<CheckStandard> allRows = rows;
        Map<Integer, float[]> vecMap = vectors;

        // 检索范围：优先 设备类型 + 专业；无结果时自动放宽
        List<CheckStandard> scoped = allRows;
        if (equipmentType != null && !equipmentType.isBlank()) {
            List<CheckStandard> byType = new ArrayList<>();
            for (CheckStandard r : scoped) if (equipmentType.equals(r.equipmentType())) byType.add(r);
            if (!byType.isEmpty()) scoped = byType;
        }
        if (major != null && !major.isBlank()) {
            List<CheckStandard> byMajor = new ArrayList<>();
            for (CheckStandard r : scoped) if (major.equals(r.inspectMajor())) byMajor.add(r);
            if (!byMajor.isEmpty()) scoped = byMajor;
        }
        Set<Integer> scopedSeqs = new LinkedHashSet<>();
        for (CheckStandard r : scoped) scopedSeqs.add(r.seq());

        int directHits = countDirectHits(allRows, q);
        List<Scored> keywordScored = keywordScore(scoped, terms);

        // 向量召回 top40（余弦；向量已 L2 归一，点积即余弦）
        Map<Integer, Double> vectorScores = new HashMap<>();
        if (!q.isEmpty()) {
            float[] qvec = embedder.embedQuery(q);
            List<double[]> sims = new ArrayList<>();
            for (CheckStandard r : scoped) {
                float[] v = vecMap.get(r.seq());
                if (v == null) v = embedder.embedText(documentText(r));
                double sim = HashEmbedder.cosine(v, qvec);
                sims.add(new double[]{r.seq(), sim});
            }
            sims.sort((a, b) -> {
                int c = Double.compare(b[1], a[1]);
                return c != 0 ? c : Integer.compare((int) a[0], (int) b[0]);
            });
            int k = Math.min(40, sims.size());
            for (int i = 0; i < k; i++) {
                double[] p = sims.get(i);
                if (p[1] > -1.0) vectorScores.put((int) p[0], p[1]);
            }
        }

        double maxKw = 1.0;
        Map<Integer, Double> kwMap = new HashMap<>();
        for (Scored s : keywordScored) {
            kwMap.put(s.seq, s.score);
            if (s.score > maxKw) maxKw = s.score;
        }
        Map<Integer, CheckStandard> rowMap = new HashMap<>();
        for (CheckStandard r : scoped) rowMap.put(r.seq(), r);

        Set<Integer> candidates = new LinkedHashSet<>();
        candidates.addAll(kwMap.keySet());
        candidates.addAll(vectorScores.keySet());

        List<Ranked> ranked = new ArrayList<>();
        for (Integer seq : candidates) {
            CheckStandard row = rowMap.get(seq);
            if (row == null) continue;
            double kwNorm = kwMap.getOrDefault(seq, 0.0) / maxKw;
            double vec = Math.max(0.0, vectorScores.getOrDefault(seq, 0.0));
            double score = KEYWORD_WEIGHT * kwNorm + VECTOR_WEIGHT * vec;
            if (equipmentName != null && !equipmentName.isBlank() && equipmentName.equals(row.equipmentName())) score += 0.06;
            if (major != null && !major.isBlank() && major.equals(row.inspectMajor())) score += 0.04;
            boolean inKw = kwMap.containsKey(seq);
            boolean inVec = vectorScores.containsKey(seq);
            String match = inKw && inVec ? "hybrid" : (inKw ? "keyword" : "semantic");
            ranked.add(new Ranked(score, row, match));
        }
        ranked.sort((a, b) -> {
            int c = Double.compare(b.score, a.score);
            return c != 0 ? c : Integer.compare(a.row.seq(), b.row.seq());
        });

        int limit = Math.min(Math.max(topK, 1), ranked.size());
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            Ranked rk = ranked.get(i);
            CheckStandard row = rk.row;
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("seq", row.seq());
            it.put("equipment_type", row.equipmentType());
            it.put("equipment_name", row.equipmentName());
            it.put("inspect_part", row.inspectPart());
            it.put("inspect_item", (row.inspectItem() == null || row.inspectItem().isBlank()) ? row.inspectPart() : row.inspectItem());
            it.put("standard_text", row.standardText());
            it.put("inspect_major", row.inspectMajor());
            it.put("cycle", formatCycle(row));
            it.put("score", round(rk.score, 4));
            it.put("keyword_score", round(kwMap.getOrDefault(row.seq(), 0.0), 3));
            it.put("vector_score", round(vectorScores.getOrDefault(row.seq(), 0.0), 4));
            it.put("match", rk.match);
            List<String> matched = matchedTerms(row, terms);
            it.put("matched_terms", matched.subList(0, Math.min(matched.size(), 6)));
            items.add(it);
        }

        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("equipment_type", equipmentType);
        scope.put("major", major);
        scope.put("candidate_count", scoped.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", q);
        out.put("expanded_terms", terms.subList(0, Math.min(terms.size(), 12)));
        out.put("related_terms", Synonyms.expandRelatedTerms(q));
        out.put("scope", scope);
        out.put("keyword_direct_hits", directHits);
        out.put("keyword_expanded_hits", keywordScored.size());
        out.put("semantic_hits", vectorScores.size());
        out.put("items", items);
        return out;
    }

    private static String formatCycle(CheckStandard row) {
        boolean hasVal = row.cycleValue() != null && !row.cycleValue().isBlank();
        boolean hasUnit = row.cycleUnit() != null && !row.cycleUnit().isBlank();
        if (hasVal && hasUnit) return row.cycleValue() + row.cycleUnit();
        return "—";
    }

    private static int countDirectHits(List<CheckStandard> rows, String q) {
        if (q == null || q.isEmpty()) return 0;
        String probe = q.length() <= 24 ? q : q.substring(0, 24);
        int count = 0;
        for (CheckStandard row : rows) {
            String haystack = joinNonEmpty(row.inspectPart(), row.inspectItem(), row.standardText(), row.equipmentType());
            if (!probe.isEmpty() && haystack.contains(probe)) count++;
        }
        return count;
    }

    private static String joinNonEmpty(String... parts) {
        List<String> out = new ArrayList<>();
        for (String p : parts) if (p != null && !p.isEmpty()) out.add(p);
        return String.join(" ", out);
    }

    private static List<String> matchedTerms(CheckStandard row, List<String> terms) {
        String haystack = joinNonEmpty(row.inspectPart(), row.inspectItem(), row.standardText(), row.inspectMajor(), row.equipmentType());
        List<String> out = new ArrayList<>();
        for (String t : terms) if (t != null && !t.isEmpty() && haystack.contains(t)) out.add(t);
        return out;
    }

    private static List<Scored> keywordScore(List<CheckStandard> rows, List<String> terms) {
        List<Scored> scored = new ArrayList<>();
        if (rows.isEmpty() || terms.isEmpty()) return scored;
        for (CheckStandard row : rows) {
            String[] fields = {
                    nvl(row.inspectPart()), nvl(row.inspectItem()), nvl(row.standardText()),
                    nvl(row.equipmentType()), nvl(row.inspectMajor())
            };
            double total = 0.0;
            Set<String> hitTerms = new LinkedHashSet<>();
            List<String> relatedOfPart = Synonyms.expandRelatedTerms(fields[0]);
            for (String term : terms) {
                double base = (Synonyms.PRIORITY_TERMS.contains(term) || relatedOfPart.contains(term)) ? 2.0 : 1.0;
                for (int f = 0; f < FIELD_ORDER.length; f++) {
                    if (fields[f].contains(term)) {
                        total += base * FIELD_WEIGHTS[f];
                        hitTerms.add(term);
                        break;
                    }
                }
            }
            if (total > 0) {
                total += hitTerms.size() * 1.5;
                scored.add(new Scored(row.seq(), total));
            }
        }
        scored.sort((a, b) -> Double.compare(b.score, a.score));
        return scored;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    private static double round(double v, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(v * factor) / factor;
    }

    private record Scored(int seq, double score) {
    }

    private record Ranked(double score, CheckStandard row, String match) {
    }
}