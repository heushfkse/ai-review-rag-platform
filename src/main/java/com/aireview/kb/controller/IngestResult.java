package com.aireview.kb.controller;

/**
 * 文档入库结果：provider 为实际生效的 embedding provider（发生过兜底时可能是 hash）。
 */
public record IngestResult(Long docId, String docName, int chunkCount, String embeddingProvider,
                           long elapsedMs, boolean duplicated) {
}
