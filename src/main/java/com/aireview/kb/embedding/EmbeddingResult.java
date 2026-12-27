package com.aireview.kb.embedding;

/**
 * 一次 embedding 的结果：provider 为实际生效的 provider（可能与期望不同，发生兜底时 fallback=true）。
 */
public record EmbeddingResult(float[] vector, String provider, boolean fallback) {
}
