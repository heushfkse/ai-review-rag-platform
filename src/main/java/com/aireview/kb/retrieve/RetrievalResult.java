package com.aireview.kb.retrieve;

import java.util.List;

/**
 * 混合检索结果。degraded=true 表示没检索到规范（或 embedding 不可用），调用方应走降级 Prompt。
 */
public record RetrievalResult(List<RetrievedChunk> chunks, boolean degraded, long latencyMs,
                              int hitCount, double topScore) {

    public static RetrievalResult empty(long latencyMs) {
        return new RetrievalResult(List.of(), true, latencyMs, 0, 0d);
    }

    public boolean isEmpty() {
        return chunks == null || chunks.isEmpty();
    }
}
