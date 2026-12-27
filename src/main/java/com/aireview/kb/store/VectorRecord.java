package com.aireview.kb.store;

/**
 * 内存向量库中的一条记录（含检索需要的元数据，避免检索时回表）。
 */
public record VectorRecord(Long chunkId, Long docId, Long kbId, String headingPath,
                           String content, String keywords, float[] vector) {

    public int dim() {
        return vector == null ? 0 : vector.length;
    }
}
