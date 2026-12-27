package com.aireview.kb.retrieve;

import com.aireview.config.AppProperties;
import com.aireview.kb.KbDocument;
import com.aireview.kb.KbDocumentMapper;
import com.aireview.kb.KbInfo;
import com.aireview.kb.KbInfoMapper;
import com.aireview.kb.embedding.EmbeddingResult;
import com.aireview.kb.embedding.EmbeddingService;
import com.aireview.kb.store.ScoredRecord;
import com.aireview.kb.store.VectorRecord;
import com.aireview.kb.store.VectorStore;
import com.aireview.observability.MetricsRecorder;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridRetrieverTest {

    private VectorStore vectorStore;
    private EmbeddingService embeddingService;
    private KbInfoMapper kbInfoMapper;
    private KbDocumentMapper documentMapper;
    private RetrievalLogMapper retrievalLogMapper;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        // 纯单测没有 Spring 容器，需要手动初始化 MyBatis-Plus 的实体元信息（lambda 列名缓存）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), KbDocument.class);

        AppProperties props = new AppProperties();
        vectorStore = mock(VectorStore.class);
        embeddingService = mock(EmbeddingService.class);
        kbInfoMapper = mock(KbInfoMapper.class);
        documentMapper = mock(KbDocumentMapper.class);
        retrievalLogMapper = mock(RetrievalLogMapper.class);

        KbInfo kb = new KbInfo();
        kb.setId(1L);
        kb.setName("kb");
        kb.setEmbeddingProvider("hash");
        kb.setEmbeddingDim(2);
        when(kbInfoMapper.selectById(1L)).thenReturn(kb);
        when(embeddingService.embed(eq("hash"), anyString()))
                .thenReturn(new EmbeddingResult(new float[]{1f, 0f}, "hash", false));

        KbDocument doc = new KbDocument();
        doc.setId(100L);
        doc.setName("SQL 安全规范.md");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));

        retriever = new HybridRetriever(props, vectorStore, embeddingService, kbInfoMapper,
                documentMapper, retrievalLogMapper, new MetricsRecorder(new SimpleMeterRegistry()));
    }

    private VectorRecord record(long chunkId, long docId, String keywords) {
        return new VectorRecord(chunkId, docId, 1L, "SQL > 注入", "内容 " + chunkId, keywords, new float[]{1f, 0f});
    }

    @Test
    @DisplayName("RRF 融合：双通道命中的块排第一，重复项被去重")
    void rrfFusionAndDedup() {
        VectorRecord a = record(11L, 100L, "sql,注入,参数");
        VectorRecord b = record(12L, 100L, "异常,日志");
        when(vectorStore.search(eq(1L), any(), anyInt()))
                .thenReturn(List.of(new ScoredRecord(a, 0.9), new ScoredRecord(b, 0.5)));
        when(vectorStore.all(1L)).thenReturn(List.of(a, b));

        RetrievalResult result = retriever.retrieve(1L, "sql 注入 参数", 3);

        assertEquals(2, result.chunks().size(), "两个块都应命中，且 a 不应重复出现");
        assertEquals(11L, result.chunks().get(0).chunkId(), "向量+关键词双通道命中应排第一");
        assertEquals(12L, result.chunks().get(1).chunkId());
        assertTrue(result.chunks().get(0).fusedScore() > result.chunks().get(1).fusedScore());
        assertTrue(result.chunks().get(0).keywordScore() > 0, "a 的关键词覆盖率应大于 0");
        assertEquals("SQL 安全规范.md", result.chunks().get(0).docName());
        verify(retrievalLogMapper, timeout(1000).times(1)).insert(any(RetrievalLog.class));
        assertTrue(!result.degraded());
    }

    @Test
    @DisplayName("仅关键词命中且低于阈值时被过滤，最终无结果则降级")
    void thresholdFilterAndDegrade() {
        // 向量通道无命中；关键词通道只有一个弱相关块（rank1），fused=0.35/61 < 0.01 阈值
        VectorRecord weak = record(21L, 100L, "日志");
        when(vectorStore.search(eq(1L), any(), anyInt())).thenReturn(List.of());
        when(vectorStore.all(1L)).thenReturn(List.of(weak));

        RetrievalResult result = retriever.retrieve(1L, "sql 注入 参数", 3);

        assertTrue(result.degraded(), "无有效结果应标记 degraded");
        assertEquals(0, result.hitCount());
        assertTrue(result.chunks().isEmpty());
    }

    @Test
    @DisplayName("空知识库直接返回降级结果")
    void emptyKb() {
        when(vectorStore.search(eq(1L), any(), anyInt())).thenReturn(List.of());
        when(vectorStore.all(1L)).thenReturn(List.of());
        RetrievalResult result = retriever.retrieve(1L, "任意查询", 3);
        assertTrue(result.degraded());
    }
}
