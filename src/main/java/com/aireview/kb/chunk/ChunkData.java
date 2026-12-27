package com.aireview.kb.chunk;

/**
 * 分块结果。seq 从 1 开始，headingPath 形如 "规范 > 命名 > 变量"。
 */
public record ChunkData(int seq, String headingPath, String content, String keywords, int tokenEstimate) {
}
