package com.aireview.kb.store;

import java.util.List;

/**
 * 向量存储抽象：本项目用内存实现（可运行的最小向量库），
 * 生产可替换 Milvus / pgvector / Qdrant，只要实现本接口即可。
 */
public interface VectorStore {

    void addAll(Long kbId, List<VectorRecord> records);

    void removeByDoc(Long kbId, Long docId);

    void removeByKb(Long kbId);

    /** 清空内存索引并重新从库里全量加载 */
    void rebuild(Long kbId);

    List<ScoredRecord> search(Long kbId, float[] query, int topK);

    List<VectorRecord> all(Long kbId);

    int size(Long kbId);
}
