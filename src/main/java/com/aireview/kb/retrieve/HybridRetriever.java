package com.aireview.kb.retrieve;

import com.aireview.common.HashUtils;
import com.aireview.config.AppProperties;
import com.aireview.kb.KbDocument;
import com.aireview.kb.KbDocumentMapper;
import com.aireview.kb.KbInfo;
import com.aireview.kb.KbInfoMapper;
import com.aireview.kb.chunk.Tokenizer;
import com.aireview.kb.embedding.EmbeddingResult;
import com.aireview.kb.embedding.EmbeddingService;
import com.aireview.kb.store.ScoredRecord;
import com.aireview.kb.store.VectorRecord;
import com.aireview.kb.store.VectorStore;
import com.aireview.observability.MetricsRecorder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 混合检索：向量 topN 与关键词 topN 各自排名 → 去重 → RRF 融合 → 阈值过滤 → 降级判定。
 *
 * RRF: score(d) = w_vec / (k + rank_vec(d)) + w_kw / (k + rank_kw(d))，k 默认 60。
 */
@Component
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    private final AppProperties.Retrieve cfg;
    private final VectorStore vectorStore;
    private final EmbeddingService embeddingService;
    private final KbInfoMapper kbInfoMapper;
    private final KbDocumentMapper documentMapper;
    private final RetrievalLogMapper retrievalLogMapper;
    private final MetricsRecorder metrics;

    public HybridRetriever(AppProperties props, VectorStore vectorStore, EmbeddingService embeddingService,
                           KbInfoMapper kbInfoMapper, KbDocumentMapper documentMapper,
                           RetrievalLogMapper retrievalLogMapper, MetricsRecorder metrics) {
        this.cfg = props.getRetrieve();
        this.vectorStore = vectorStore;
        this.embeddingService = embeddingService;
        this.kbInfoMapper = kbInfoMapper;
        this.documentMapper = documentMapper;
        this.retrievalLogMapper = retrievalLogMapper;
        this.metrics = metrics;
    }

    public RetrievalResult retrieve(Long kbId, String query, int topK) {
        return retrieve(kbId, query, topK, null);
    }

    public RetrievalResult retrieve(Long kbId, String query, int topK, String taskId) {
        int limit = topK > 0 ? topK : cfg.getTopK();
        long start = System.currentTimeMillis();
        if (kbId == null || query == null || query.isBlank()) {
            return RetrievalResult.empty(0);
        }
        KbInfo kb = kbInfoMapper.selectById(kbId);
        if (kb == null) {
            return RetrievalResult.empty(0);
        }
        int candidateN = Math.max(limit * Math.max(1, cfg.getCandidateMultiplier()), limit * 2);

        Map<Long, double[]> acc = new HashMap<>();
        // 1) 向量召回
        EmbeddingResult embedding = embeddingService.embed(kb.getEmbeddingProvider(), query);
        List<ScoredRecord> vectorHits = vectorStore.search(kbId, embedding.vector(), candidateN);
        for (int i = 0; i < vectorHits.size(); i++) {
            ScoredRecord hit = vectorHits.get(i);
            double[] slot = acc.computeIfAbsent(hit.record().chunkId(), k -> new double[6]);
            slot[0] = hit.score();
            slot[1] = i + 1;
        }
        // 2) 关键词召回（keywords 覆盖率）
        Set<String> queryTokens = Tokenizer.tokenSet(query);
        List<VectorRecord> all = vectorStore.all(kbId);
        record Kw(Long chunkId, double coverage) {
        }
        List<Kw> kwHits = new ArrayList<>();
        if (!queryTokens.isEmpty()) {
            for (VectorRecord record : all) {
                double coverage = coverage(record.keywords(), queryTokens);
                if (coverage > 0) {
                    kwHits.add(new Kw(record.chunkId(), coverage));
                }
            }
        }
        kwHits.sort(Comparator.comparingDouble(Kw::coverage).reversed());
        List<Kw> kwTop = kwHits.size() <= candidateN ? kwHits : kwHits.subList(0, candidateN);
        for (int i = 0; i < kwTop.size(); i++) {
            Kw kw = kwTop.get(i);
            double[] slot = acc.computeIfAbsent(kw.chunkId(), k -> new double[6]);
            slot[2] = kw.coverage();
            slot[3] = i + 1;
        }
        // 3) RRF 融合
        int k = Math.max(1, cfg.getRrfK());
        List<Long> ids = new ArrayList<>(acc.keySet());
        for (Long chunkId : ids) {
            double[] slot = acc.get(chunkId);
            double fused = 0;
            if (slot[1] > 0) {
                fused += cfg.getVectorWeight() / (k + slot[1]);
            }
            if (slot[3] > 0) {
                fused += cfg.getKeywordWeight() / (k + slot[3]);
            }
            slot[4] = fused;
        }
        List<Long> kept = ids.stream()
                .filter(id -> acc.get(id)[4] >= cfg.getMinFusedScore())
                .sorted((a, b) -> Double.compare(acc.get(b)[4], acc.get(a)[4]))
                .limit(limit)
                .collect(Collectors.toList());

        Map<Long, VectorRecord> recordMap = all.stream()
                .collect(Collectors.toMap(VectorRecord::chunkId, r -> r, (x, y) -> x));
        Map<Long, String> docNames = docNames(kept.stream().map(id -> recordMap.get(id).docId()).collect(Collectors.toSet()));

        List<RetrievedChunk> chunks = new ArrayList<>(kept.size());
        for (Long chunkId : kept) {
            VectorRecord record = recordMap.get(chunkId);
            double[] slot = acc.get(chunkId);
            chunks.add(new RetrievedChunk(chunkId, record.docId(), docNames.get(record.docId()),
                    record.headingPath(), snippet(record.content()),
                    round(slot[0]), round(slot[2]), round(slot[4])));
        }
        long latency = System.currentTimeMillis() - start;
        boolean degraded = chunks.isEmpty();
        double topScore = chunks.isEmpty() ? 0d : chunks.get(0).fusedScore();
        metrics.onRetrieval(latency);
        writeLog(taskId, query, chunks, degraded, latency, topScore);
        log.info("检索完成 kb={} queryHash={} 命中={} top={} 降级={} 耗时={}ms",
                kbId, HashUtils.sha256(query, 12), chunks.size(), round(topScore), degraded, latency);
        return new RetrievalResult(chunks, degraded, latency, chunks.size(), topScore);
    }

    private double coverage(String keywords, Set<String> queryTokens) {
        if (keywords == null || keywords.isBlank() || queryTokens.isEmpty()) {
            return 0d;
        }
        Set<String> chunkTokens = new LinkedHashSet<>(Arrays.asList(keywords.split(",")));
        int hit = 0;
        for (String t : queryTokens) {
            if (chunkTokens.contains(t)) {
                hit++;
            }
        }
        return (double) hit / queryTokens.size();
    }

    private Map<Long, String> docNames(Set<Long> docIds) {
        if (docIds.isEmpty()) {
            return Map.of();
        }
        List<KbDocument> docs = documentMapper.selectList(
                Wrappers.<KbDocument>lambdaQuery().in(KbDocument::getId, docIds).select(KbDocument::getId, KbDocument::getName));
        Map<Long, String> map = new HashMap<>();
        for (KbDocument doc : docs) {
            map.put(doc.getId(), doc.getName());
        }
        return map;
    }

    private void writeLog(String taskId, String query, List<RetrievedChunk> chunks, boolean degraded,
                          long latency, double topScore) {
        try {
            RetrievalLog row = new RetrievalLog();
            row.setTaskId(taskId);
            row.setQueryHash(HashUtils.sha256(query));
            row.setHitCount(chunks.size());
            row.setTopScore(round(topScore));
            row.setDegraded(degraded ? 1 : 0);
            row.setLatencyMs(latency);
            String ids = chunks.stream().map(c -> String.valueOf(c.chunkId())).collect(Collectors.joining(","));
            row.setChunkIds(ids.length() > 500 ? ids.substring(0, 500) : ids);
            row.setCreatedAt(LocalDateTime.now());
            retrievalLogMapper.insert(row);
        } catch (Exception e) {
            log.warn("写检索日志失败: {}", e.getMessage());
        }
    }

    private String snippet(String content) {
        if (content == null) {
            return "";
        }
        String flat = content.replaceAll("\\s+", " ").strip();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }

    private double round(double v) {
        return Math.round(v * 1_000_000d) / 1_000_000d;
    }

    /** 供评测统计：用于生成 prompt 的规范片段文本 */
    public static String evidenceText(List<RetrievedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (RetrievedChunk c : chunks) {
            sb.append("【规范片段 ").append(i++).append("】")
                    .append("文档: ").append(c.docName() == null ? "-" : c.docName())
                    .append(" | 章节: ").append(c.headingPath() == null ? "-" : c.headingPath())
                    .append('\n').append(c.snippet()).append("\n\n");
        }
        return sb.toString().strip();
    }

}
