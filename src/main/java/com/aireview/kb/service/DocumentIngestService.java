package com.aireview.kb.service;

import com.aireview.common.BizException;
import com.aireview.common.HashUtils;
import com.aireview.config.AppProperties;
import com.aireview.kb.KbChunk;
import com.aireview.kb.KbChunkMapper;
import com.aireview.kb.KbDocument;
import com.aireview.kb.KbDocumentMapper;
import com.aireview.kb.KbInfo;
import com.aireview.kb.KbInfoMapper;
import com.aireview.kb.KbInfoMapper;
import com.aireview.kb.chunk.ChunkData;
import com.aireview.kb.chunk.CleanedText;
import com.aireview.kb.chunk.CodeAwareChunker;
import com.aireview.kb.chunk.TextCleaner;
import com.aireview.kb.controller.IngestResult;
import com.aireview.kb.embedding.EmbeddingResult;
import com.aireview.kb.embedding.EmbeddingService;
import com.aireview.kb.store.VectorCodec;
import com.aireview.kb.store.VectorRecord;
import com.aireview.kb.store.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 同步 ETL：清洗 → 分块 → Embedding → 入库 → 更新内存向量索引。
 */
@Service
public class DocumentIngestService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestService.class);

    private final TextCleaner textCleaner;
    private final CodeAwareChunker chunker;
    private final EmbeddingService embeddingService;
    private final VectorStore vectorStore;
    private final KbDocumentMapper documentMapper;
    private final KbChunkMapper chunkMapper;
    private final KbInfoMapper kbInfoMapper;
    private final AppProperties.Chunk chunkCfg;

    public DocumentIngestService(TextCleaner textCleaner, CodeAwareChunker chunker, EmbeddingService embeddingService,
                                 VectorStore vectorStore, KbDocumentMapper documentMapper,
                                 KbChunkMapper chunkMapper, KbInfoMapper kbInfoMapper, AppProperties props) {
        this.textCleaner = textCleaner;
        this.chunker = chunker;
        this.embeddingService = embeddingService;
        this.vectorStore = vectorStore;
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
        this.kbInfoMapper = kbInfoMapper;
        this.chunkCfg = props.getChunk();
    }

    @Transactional(rollbackFor = Exception.class)
    public IngestResult ingest(KbInfo kb, String fileName, String rawContent) {
        long start = System.currentTimeMillis();
        String name = normalizeName(fileName);
        CleanedText cleaned = textCleaner.clean(rawContent, name);
        String contentHash = HashUtils.sha256(cleaned.content());

        KbDocument duplicated = documentMapper.selectOne(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<KbDocument>lambdaQuery().eq(KbDocument::getKbId, kb.getId()).eq(KbDocument::getContentHash, contentHash));
        if (duplicated != null && KbDocument.STATUS_INGESTED.equals(duplicated.getStatus())) {
            log.info("文档内容已存在，跳过重复入库 kb={} doc={} hash={}", kb.getId(), duplicated.getId(), contentHash.substring(0, 12));
            return new IngestResult(duplicated.getId(), duplicated.getName(), duplicated.getChunkCount(),
                    kb.getEmbeddingProvider(), System.currentTimeMillis() - start, true);
        }

        List<ChunkData> chunks = chunker.chunk(cleaned, name);
        if (chunks.isEmpty()) {
            throw BizException.badRequest("分块后无有效内容（清理后文档过短，最小块 " + chunkCfg.getMinSize() + " 字符）");
        }

        KbDocument doc = new KbDocument();
        doc.setKbId(kb.getId());
        doc.setName(name);
        doc.setSourceType(cleaned.extension());
        doc.setContentHash(contentHash);
        doc.setCharCount(cleaned.content().length());
        doc.setChunkCount(chunks.size());
        doc.setStatus(KbDocument.STATUS_INGESTED);
        doc.setCreatedAt(LocalDateTime.now());
        documentMapper.insert(doc);

        // 先整体算向量：一旦发生 provider 兜底，就把整篇文档统一用兜底 provider 重算，
        // 避免同一文档内维度混用（混用会在检索时被判为不一致而跳过）
        String expected = kb.getEmbeddingProvider();
        List<EmbeddingResult> embeddings = new ArrayList<>(chunks.size());
        boolean anyFallback = false;
        for (ChunkData chunk : chunks) {
            EmbeddingResult result = embeddingService.embed(expected, chunk.content());
            anyFallback |= result.fallback();
            embeddings.add(result);
        }
        String providerUsed = embeddings.isEmpty() ? expected : embeddings.get(embeddings.size() - 1).provider();
        if (anyFallback && !providerUsed.equals(expected)) {
            log.warn("知识库 kb={} 的 embedding provider 由 {} 降级为 {}，整篇文档重算以保证维度一致",
                    kb.getId(), expected, providerUsed);
            embeddings.clear();
            for (ChunkData chunk : chunks) {
                embeddings.add(embeddingService.embed(providerUsed, chunk.content()));
            }
            kb.setEmbeddingProvider(providerUsed);
            kb.setEmbeddingDim(embeddings.get(0).vector().length);
            kbInfoMapper.updateById(kb);
        }

        List<VectorRecord> records = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            ChunkData chunk = chunks.get(i);
            EmbeddingResult embedding = embeddings.get(i);
            KbChunk entity = new KbChunk();
            entity.setKbId(kb.getId());
            entity.setDocId(doc.getId());
            entity.setSeq(chunk.seq());
            entity.setHeadingPath(chunk.headingPath());
            entity.setContent(chunk.content());
            entity.setKeywords(chunk.keywords());
            entity.setTokenEstimate(chunk.tokenEstimate());
            entity.setEmbedding(VectorCodec.toJson(embedding.vector()));
            entity.setEmbeddingDim(embedding.vector().length);
            entity.setCreatedAt(LocalDateTime.now());
            chunkMapper.insert(entity);
            records.add(new VectorRecord(entity.getId(), doc.getId(), kb.getId(), chunk.headingPath(),
                    chunk.content(), chunk.keywords(), embedding.vector()));
        }
        documentMapper.updateById(doc);
        vectorStore.addAll(kb.getId(), records);

        long elapsed = System.currentTimeMillis() - start;
        log.info("文档入库完成 kb={} doc={} name={} chunks={} provider={} fallback={} 耗时={}ms",
                kb.getId(), doc.getId(), name, chunks.size(), providerUsed, anyFallback, elapsed);
        return new IngestResult(doc.getId(), name, chunks.size(), providerUsed, elapsed, false);
    }

    private String normalizeName(String fileName) {
        String name = fileName == null || fileName.isBlank() ? "untitled.txt" : fileName.strip();
        if (name.length() > 200) {
            name = name.substring(0, 200);
        }
        return name;
    }
}
