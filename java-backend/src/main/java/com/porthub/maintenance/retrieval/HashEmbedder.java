package com.porthub.maintenance.retrieval;

import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 与 Python HashEmbedder 保持同算法的离线向量化：
 * 字符 1/2/3-gram 带符号 BLAKE2b-64 哈希 → 384 维 float 向量 → L2 归一。
 */
@Component
public class HashEmbedder {
    public static final String NAME = "hash-ngram";

    private static final Pattern PUNCT_RE = Pattern.compile("[^\\w\\u4e00-\\u9fff]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern SPACE_RE = Pattern.compile("\\s+");

    private final int dim;

    public HashEmbedder() {
        this(384);
    }

    public HashEmbedder(int dim) {
        this.dim = dim;
    }

    public int dim() {
        return dim;
    }

    private static String normalize(String text) {
        String s = (text == null ? "" : text).toLowerCase(Locale.ROOT).replace('\u3000', ' ');
        s = PUNCT_RE.matcher(s).replaceAll(" ");
        return SPACE_RE.matcher(s).replaceAll(" ").trim();
    }

    private void accumulate(float[] vec, String feature, double weight) {
        Blake2bDigest digest = new Blake2bDigest(64); // 64 bits = 8 bytes，对应 Python blake2b(digest_size=8)
        byte[] bytes = feature.getBytes(StandardCharsets.UTF_8);
        digest.update(bytes, 0, bytes.length);
        byte[] out = new byte[8];
        digest.doFinal(out, 0);
        // Python int.from_bytes(digest, "little")：先转为大端字节序再构造无符号整数
        byte[] bigEndian = new byte[8];
        for (int i = 0; i < 8; i++) bigEndian[i] = out[7 - i];
        BigInteger value = new BigInteger(1, bigEndian);
        int idx = value.mod(BigInteger.valueOf(dim)).intValue();
        boolean positive = value.testBit(32); // (value >> 32) & 1
        vec[idx] += (float) (positive ? weight : -weight);
    }

    public float[] embedText(String text) {
        float[] vec = new float[dim];
        String norm = normalize(text);
        if (norm.isEmpty()) return vec;
        for (String run : norm.split(" ")) {
            if (run.isEmpty()) continue;
            int n = run.length();
            for (int i = 0; i < n; i++) {
                accumulate(vec, "u:" + run.charAt(i), 0.5);
            }
            for (int i = 0; i < n - 1; i++) {
                accumulate(vec, "b:" + run.substring(i, i + 2), 1.0);
            }
            for (int i = 0; i < n - 2; i++) {
                accumulate(vec, "t:" + run.substring(i, i + 3), 2.0);
            }
        }
        double normVal = 0.0;
        for (float v : vec) normVal += v * v;
        normVal = Math.sqrt(normVal);
        if (normVal > 0) {
            for (int i = 0; i < dim; i++) vec[i] = (float) (vec[i] / normVal);
        }
        return vec;
    }

    public float[] embedQuery(String text) {
        return embedText(Synonyms.buildQueryText(text));
    }

    public static double cosine(float[] a, float[] b) {
        double dot = 0.0;
        for (int i = 0; i < a.length; i++) dot += a[i] * b[i];
        return dot;
    }
}