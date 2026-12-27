package com.aireview.kb.controller;

import com.aireview.common.ApiResponse;
import com.aireview.common.BizException;
import com.aireview.kb.KbDocument;
import com.aireview.kb.KbInfo;
import com.aireview.kb.chunk.TextCleaner;
import com.aireview.kb.service.KbService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@Tag(name = "知识库")
@RestController
@RequestMapping("/api/kb")
public class KbController {

    private final KbService kbService;

    public KbController(KbService kbService) {
        this.kbService = kbService;
    }

    @Operation(summary = "创建知识库")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<KbInfo> create(@Valid @RequestBody CreateKbRequest request) {
        return ApiResponse.ok(kbService.create(request));
    }

    @Operation(summary = "知识库列表")
    @GetMapping
    public ApiResponse<List<KbInfo>> list() {
        return ApiResponse.ok(kbService.list());
    }

    @Operation(summary = "知识库详情")
    @GetMapping("/{id}")
    public ApiResponse<KbInfo> get(@PathVariable Long id) {
        return ApiResponse.ok(kbService.get(id));
    }

    @Operation(summary = "导入文档（JSON：name + content）")
    @PostMapping(value = "/{id}/documents", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<IngestResult> ingestJson(@PathVariable Long id, @Valid @RequestBody IngestJsonRequest request) {
        return ApiResponse.ok(kbService.ingest(id, request.name(), request.content()));
    }

    @Operation(summary = "导入文档（multipart 文件：.md/.txt/.java/.sql 等）")
    @PostMapping(value = "/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<IngestResult> ingestFile(@PathVariable Long id, @RequestPart("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("文件为空");
        }
        String name = file.getOriginalFilename();
        if (!TextCleaner.supported(name)) {
            throw BizException.badRequest("不支持的文件类型: " + name);
        }
        String content;
        try {
            content = new String(file.getBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw BizException.badRequest("读取文件失败: " + e.getMessage());
        }
        return ApiResponse.ok(kbService.ingest(id, name, content));
    }

    @Operation(summary = "文档列表")
    @GetMapping("/{id}/documents")
    public ApiResponse<List<KbDocument>> documents(@PathVariable Long id) {
        return ApiResponse.ok(kbService.listDocuments(id));
    }

    @Operation(summary = "删除文档（同时清理向量索引）")
    @DeleteMapping("/documents/{docId}")
    public ApiResponse<Map<String, Object>> deleteDocument(@PathVariable Long docId) {
        kbService.deleteDocument(docId);
        return ApiResponse.ok(Map.of("docId", docId, "deleted", true));
    }

    @Operation(summary = "混合检索")
    @PostMapping("/{id}/search")
    public ApiResponse<SearchResponse> search(@PathVariable Long id, @Valid @RequestBody SearchRequest request) {
        return ApiResponse.ok(kbService.search(id, request.query(), request.topK()));
    }

    @Operation(summary = "重建内存向量索引")
    @PostMapping("/{id}/rebuild-index")
    public ApiResponse<Map<String, Object>> rebuild(@PathVariable Long id) {
        int size = kbService.rebuildIndex(id);
        return ApiResponse.ok(Map.of("kbId", id, "chunks", size));
    }
}
