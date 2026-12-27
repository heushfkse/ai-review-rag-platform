package com.aireview.kb.service;

import com.aireview.common.BizException;
import com.aireview.kb.KbChunk;
import com.aireview.kb.KbChunkMapper;
import com.aireview.kb.KbDocument;
import com.aireview.kb.KbDocumentMapper;
import com.aireview.kb.KbInfo;
import com.aireview.kb.KbInfoMapper;
import com.aireview.kb.controller.CreateKbRequest;
import com.aireview.kb.controller.IngestResult;
import com.aireview.kb.controller.SearchResponse;
import com.aireview.kb.embedding.EmbeddingService;
import com.aireview.kb.retrieve.HybridRetriever;
import com.aireview.kb.retrieve.RetrievalResult;
import com.aireview.kb.store.VectorStore;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class KbService {

    private static final Logger log = LoggerFactory.getLogger(KbService.class);

    private final KbInfoMapper kbInfoMapper;
    private final KbDocumentMapper documentMapper;
    private final KbChunkMapper chunkMapper;
    private final DocumentIngestService ingestService;
    private final HybridRetriever retriever;
    private final VectorStore vectorStore;
    private final EmbeddingService embeddingService;

    public KbService(KbInfoMapper kbInfoMapper, KbDocumentMapper documentMapper, KbChunkMapper chunkMapper,
                     DocumentIngestService ingestService, HybridRetriever retriever, VectorStore vectorStore,
                     EmbeddingService embeddingService) {
        this.kbInfoMapper = kbInfoMapper;
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
        this.ingestService = ingestService;
        this.retriever = retriever;
        this.vectorStore = vectorStore;
        this.embeddingService = embeddingService;
    }

    public KbInfo create(CreateKbRequest request) {
        KbInfo kb = new KbInfo();
        kb.setName(request.name().strip());
        kb.setDescription(request.description());
        kb.setEmbeddingProvider(embeddingService.activeProviderName());
        kb.setEmbeddingDim(embeddingService.activeDimension());
        kb.setCreatedAt(LocalDateTime.now());
        kbInfoMapper.insert(kb);
        log.info("创建知识库 id={} name={} provider={} dim={}", kb.getId(), kb.getName(),
                kb.getEmbeddingProvider(), kb.getEmbeddingDim());
        return kb;
    }

    public List<KbInfo> list() {
        return kbInfoMapper.selectList(Wrappers.<KbInfo>lambdaQuery().orderByDesc(KbInfo::getId));
    }

    public KbInfo get(Long kbId) {
        KbInfo kb = kbInfoMapper.selectById(kbId);
        if (kb == null) {
            throw BizException.notFound("知识库不存在: " + kbId);
        }
        return kb;
    }

    public List<KbDocument> listDocuments(Long kbId) {
        get(kbId);
        return documentMapper.selectList(Wrappers.<KbDocument>lambdaQuery()
                .eq(KbDocument::getKbId, kbId).orderByAsc(KbDocument::getId));
    }

    public IngestResult ingest(Long kbId, String fileName, String content) {
        KbInfo kb = get(kbId);
        return ingestService.ingest(kb, fileName, content);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteDocument(Long docId) {
        KbDocument doc = documentMapper.selectById(docId);
        if (doc == null) {
            throw BizException.notFound("文档不存在: " + docId);
        }
        chunkMapper.delete(Wrappers.<KbChunk>lambdaQuery().eq(KbChunk::getDocId, docId));
        documentMapper.deleteById(docId);
        vectorStore.removeByDoc(doc.getKbId(), docId);
        log.info("删除文档 doc={} kb={}（已同步清理向量索引）", docId, doc.getKbId());
    }

    public SearchResponse search(Long kbId, String query, Integer topK) {
        get(kbId);
        int k = topK == null || topK <= 0 ? 5 : Math.min(topK, 50);
        RetrievalResult result = retriever.retrieve(kbId, query, k);
        return new SearchResponse(query, k, result.degraded(), result.latencyMs(), result.chunks());
    }

    public int rebuildIndex(Long kbId) {
        get(kbId);
        vectorStore.rebuild(kbId);
        int size = vectorStore.size(kbId);
        log.info("重建内存向量索引 kb={} size={}", kbId, size);
        return size;
    }

    /** demo 初始化用：按名称查找 */
    public KbInfo findByName(String name) {
        return kbInfoMapper.selectOne(Wrappers.<KbInfo>lambdaQuery().eq(KbInfo::getName, name).last("limit 1"));
    }
}
