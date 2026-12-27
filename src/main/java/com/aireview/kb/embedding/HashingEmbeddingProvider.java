package com.aireview.kb.embedding;

import com.aireview.common.HashUtils;

import java.util.HashMap;
import java.util.Map;

/**
 * 纯本地、确定性 embedding：token 哈希到固定维度 + 次线性 TF 权重 + 符号散列，最后 L2 归一化。
 * 不依赖任何外部服务，保证没有 embedding 模型时系统依然可用（维度默认 384）。
 */
public class HashingEmbeddingProvider implements EmbeddingProvider {

    private final int dim;

    public HashingEmbeddingProvider(int dim) {
        this.dim = dim;
    }

    @Override
    public String name() {
        return "hash";
    }

    @Override
    public int dimension() {
        return dim;
    }

    @Override
    public float[] embed(String text) {
        float[] vector = new float[dim];
        Map<String, Integer> freq = new HashMap<>();
        for (String token : com.aireview.kb.chunk.Tokenizer.tokens(text)) {
            freq.merge(token, 1, Integer::sum);
        }
        if (freq.isEmpty() && text != null && !text.isBlank()) {
            freq.put(text.strip().toLowerCase(), 1);
        }
        for (Map.Entry<String, Integer> e : freq.entrySet()) {
            long h = HashUtils.fnv1a64(e.getKey());
            int idx = (int) Math.floorMod(h, (long) dim);
            float sign = ((h >>> 17) & 1L) == 0L ? 1f : -1f;
            float weight = (float) (1.0 + Math.log(e.getValue()));
            vector[idx] += sign * weight;
        }
        return l2Normalize(vector);
    }

    public static float[] l2Normalize(float[] v) {
        double sum = 0;
        for (float x : v) {
            sum += (double) x * x;
        }
        double norm = Math.sqrt(sum);
        if (norm < 1e-8) {
            return v;
        }
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (v[i] / norm);
        }
        return v;
    }
}
