package com.aireview.kb.store;

import com.aireview.kb.KbChunk;
import com.aireview.kb.KbChunkMapper;
import com.aireview.observability.MetricsRecorder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存向量库：kbId -> (chunkId -> VectorRecord)，首次访问时从 MySQL 懒加载。
 * 检索为暴力余弦相似度，规模在万级 chunk 以内表现足够；生产请替换为 Milvus/pgvector。
 */
@Component
public class InMemoryVectorStore implements VectorStore {

    private static final Logger log = LoggerFactory.getLogger(InMemoryVectorStore.class);

    private final Map<Long, Map<Long, VectorRecord>> index = new ConcurrentHashMap<>();
    private final KbChunkMapper chunkMapper;
    private final MetricsRecorder metrics;

    public InMemoryVectorStore(KbChunkMapper chunkMapper, MetricsRecorder metrics) {
        this.chunkMapper = chunkMapper;
        this.metrics = metrics;
    }

    @Override
    public void addAll(Long kbId, List<VectorRecord> records) {
        Map<Long, VectorRecord> bucket = index.computeIfAbsent(kbId, k -> new ConcurrentHashMap<>());
        for (VectorRecord r : records) {
            bucket.put(r.chunkId(), r);
        }
    }

    @Override
    public void removeByDoc(Long kbId, Long docId) {
        Map<Long, VectorRecord> bucket = index.get(kbId);
        if (bucket == null) {
            return;
        }
        bucket.values().removeIf(r -> r.docId().equals(docId));
    }

    @Override
    public void removeByKb(Long kbId) {
        index.remove(kbId);
    }

    @Override
    public void rebuild(Long kbId) {
        index.remove(kbId);
        load(kbId);
    }

    @Override
    public List<ScoredRecord> search(Long kbId, float[] query, int topK) {
        if (query == null || query.length == 0) {
            return List.of();
        }
        Map<Long, VectorRecord> bucket = bucket(kbId);
        List<ScoredRecord> scored = new ArrayList<>(bucket.size());
        int skipped = 0;
        for (VectorRecord r : bucket.values()) {
            if (r.dim() != query.length) {
                skipped++;
                continue;
            }
            double score = VectorCodec.cosine(query, r.vector());
            scored.add(new ScoredRecord(r, score));
        }
        if (skipped > 0) {
            metrics.onDimensionMismatch(skipped);
            log.warn("kb={} 有 {} 个 chunk 维度与查询向量({}) 不一致，已跳过", kbId, skipped, query.length);
        }
        scored.sort(Comparator.comparingDouble(ScoredRecord::score).reversed());
        return scored.size() <= topK ? scored : new ArrayList<>(scored.subList(0, topK));
    }

    @Override
    public List<VectorRecord> all(Long kbId) {
        return new ArrayList<>(bucket(kbId).values());
    }

    @Override
    public int size(Long kbId) {
        return bucket(kbId).size();
    }

    private Map<Long, VectorRecord> bucket(Long kbId) {
        Map<Long, VectorRecord> bucket = index.get(kbId);
        if (bucket != null) {
            return bucket;
        }
        return load(kbId);
    }

    private synchronized Map<Long, VectorRecord> load(Long kbId) {
        Map<Long, VectorRecord> existing = index.get(kbId);
        if (existing != null) {
            return existing;
        }
        long start = System.currentTimeMillis();
        List<KbChunk> chunks = chunkMapper.selectList(
                Wrappers.<KbChunk>lambdaQuery().eq(KbChunk::getKbId, kbId).select(
                        KbChunk::getId, KbChunk::getKbId, KbChunk::getDocId, KbChunk::getHeadingPath,
                        KbChunk::getContent, KbChunk::getKeywords, KbChunk::getEmbedding));
        Map<Long, VectorRecord> bucket = new ConcurrentHashMap<>();
        for (KbChunk c : chunks) {
            float[] vector = VectorCodec.fromJson(c.getEmbedding());
            bucket.put(c.getId(), new VectorRecord(c.getId(), c.getDocId(), c.getKbId(),
                    c.getHeadingPath(), c.getContent(), c.getKeywords(), vector));
        }
        index.put(kbId, bucket);
        log.info("kb={} 向量索引懒加载完成：{} chunks，{} ms", kbId, bucket.size(), System.currentTimeMillis() - start);
        return bucket;
    }
}
