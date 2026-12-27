package com.aireview.kb.store;

import com.aireview.kb.embedding.HashingEmbeddingProvider;

/**
 * 向量与 JSON 文本互转（tb_kb_chunk.embedding 存 JSON 数组）。
 */
public final class VectorCodec {

    private VectorCodec() {
    }

    public static String toJson(float[] vector) {
        if (vector == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(vector.length * 9 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(Math.round(vector[i] * 1_000_000f) / 1_000_000f);
        }
        sb.append(']');
        return sb.toString();
    }

    public static float[] fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new float[0];
        }
        String body = json.trim();
        if (body.startsWith("[")) {
            body = body.substring(1);
        }
        if (body.endsWith("]")) {
            body = body.substring(0, body.length() - 1);
        }
        if (body.isBlank()) {
            return new float[0];
        }
        String[] parts = body.split(",");
        float[] vector = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            vector[i] = Float.parseFloat(parts[i].trim());
        }
        return vector;
    }

    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) {
            return 0d;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na < 1e-12 || nb < 1e-12) {
            return 0d;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    public static float[] normalize(float[] v) {
        return HashingEmbeddingProvider.l2Normalize(v);
    }
}
