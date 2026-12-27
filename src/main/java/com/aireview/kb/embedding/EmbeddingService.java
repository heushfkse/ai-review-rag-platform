package com.aireview.kb.embedding;

import com.aireview.config.AppProperties;
import com.aireview.observability.MetricsRecorder;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Provider 选择与运行期兜底。
 * embedding.provider=auto：启动探测 /api/tags，没有 nomic-embed-text 就用 hash（WARN 日志）。
 * 运行期 ollama 失败/熔断：该次调用降级为 hash，并累计降级指标。
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

    private final AppProperties.Embedding cfg;
    private final MetricsRecorder metrics;
    private final HashingEmbeddingProvider hashing;
    private final OllamaEmbeddingProvider ollama;

    private volatile EmbeddingProvider active;

    public EmbeddingService(AppProperties props, MetricsRecorder metrics) {
        this.cfg = props.getEmbedding();
        this.metrics = metrics;
        this.hashing = new HashingEmbeddingProvider(cfg.getHashDim());
        this.ollama = new OllamaEmbeddingProvider(cfg);
    }

    @PostConstruct
    public void init() {
        String mode = cfg.getProvider() == null ? "auto" : cfg.getProvider().trim().toLowerCase();
        switch (mode) {
            case "hash" -> active = hashing;
            case "ollama" -> active = ollama;
            default -> {
                if (ollama.probeModelAvailable()) {
                    active = ollama;
                    log.info("embedding provider = ollama（模型 {}）", cfg.getOllamaModel());
                } else {
                    active = hashing;
                    log.warn("未探测到 Ollama embedding 模型 {}，embedding 降级为本地 hash（{} 维），检索仍可正常工作",
                            cfg.getOllamaModel(), cfg.getHashDim());
                }
            }
        }
        log.info("active embedding provider = {}, dim = {}", active.name(), active.dimension());
        if (active == ollama) {
            // 预热：让 Ollama 提前把模型加载进内存，避免首个业务请求就撞上冷启动超时
            long start = System.currentTimeMillis();
            try {
                ollama.embed("warmup");
                log.info("embedding 模型预热完成，耗时 {}ms", System.currentTimeMillis() - start);
            } catch (Exception e) {
                log.warn("embedding 模型预热失败（不影响启动，写入时会降级 hash）: {}", e.getMessage());
            }
        }
    }

    public EmbeddingResult embed(String text) {
        return embed(null, text);
    }

    /**
     * @param providerName 期望 provider（一般取知识库建库时记录的值）；为空则用当前 active
     */
    public EmbeddingResult embed(String providerName, String text) {
        EmbeddingProvider primary = resolve(providerName);
        try {
            float[] vector = primary.embed(text);
            if (vector == null || vector.length == 0) {
                throw new IllegalStateException("空向量");
            }
            return new EmbeddingResult(vector, primary.name(), false);
        } catch (Exception e) {
            log.warn("embedding provider [{}] 调用失败，本次降级 hash: {}", primary.name(), e.getMessage());
            metrics.onEmbeddingFallback();
            return new EmbeddingResult(hashing.embed(text), hashing.name(), true);
        }
    }

    public EmbeddingProvider resolve(String providerName) {
        if (providerName == null || providerName.isBlank()) {
            return active;
        }
        if ("ollama".equalsIgnoreCase(providerName)) {
            return ollama;
        }
        if ("hash".equalsIgnoreCase(providerName)) {
            return hashing;
        }
        return active;
    }

    public String activeProviderName() {
        return active.name();
    }

    public int activeDimension() {
        return active.dimension();
    }

    public boolean hashActive() {
        return "hash".equals(active.name());
    }
}
