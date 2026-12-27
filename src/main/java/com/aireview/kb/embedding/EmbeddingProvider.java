package com.aireview.kb.embedding;

public interface EmbeddingProvider {

    /** hash | ollama */
    String name();

    int dimension();

    /** 返回 L2 归一化后的向量；不可用时抛异常，由 EmbeddingService 决定降级 */
    float[] embed(String text);
}
