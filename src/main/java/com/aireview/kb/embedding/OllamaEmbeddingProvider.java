package com.aireview.kb.embedding;

import com.aireview.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ollama /api/embeddings 调用方：超时 3s（可配），连续失败达阈值后熔断 30s，
 * 熔断期间直接抛异常交给 EmbeddingService 走 hash 兜底，避免每个 chunk 都等 3s。
 */
public class OllamaEmbeddingProvider implements EmbeddingProvider {

    private static final Logger log = LoggerFactory.getLogger(OllamaEmbeddingProvider.class);

    private final RestClient client;
    private final AppProperties.Embedding cfg;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private volatile long circuitOpenUntil = 0L;
    private volatile int dimension = 768;

    public OllamaEmbeddingProvider(AppProperties.Embedding cfg) {
        this.cfg = cfg;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(cfg.getTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(cfg.getTimeoutMs()));
        this.client = RestClient.builder().baseUrl(cfg.getOllamaUrl()).requestFactory(factory).build();
    }

    @Override
    public String name() {
        return "ollama";
    }

    @Override
    public int dimension() {
        return dimension;
    }

    public String model() {
        return cfg.getOllamaModel();
    }

    public boolean circuitOpen() {
        return System.currentTimeMillis() < circuitOpenUntil;
    }

    @SuppressWarnings("unchecked")
    @Override
    public float[] embed(String text) {
        if (circuitOpen()) {
            throw new IllegalStateException("ollama embedding 熔断中，剩余 "
                    + (circuitOpenUntil - System.currentTimeMillis()) + "ms");
        }
        try {
            // 新版 Ollama 的 /api/embeddings 可能返回 application/octet-stream，统一按字符串取回再解析
            String raw = client.post()
                    .uri("/api/embeddings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("model", cfg.getOllamaModel(), "prompt", text))
                    .retrieve()
                    .body(String.class);
            Map<String, Object> body = raw == null ? null : objectMapper.readValue(raw, Map.class);
            if (body == null || !(body.get("embedding") instanceof java.util.List<?> list) || list.isEmpty()) {
                throw new IllegalStateException("ollama embedding 返回为空");
            }
            float[] vector = new float[list.size()];
            for (int i = 0; i < list.size(); i++) {
                vector[i] = ((Number) list.get(i)).floatValue();
            }
            dimension = vector.length;
            consecutiveFailures.set(0);
            return HashingEmbeddingProvider.l2Normalize(vector);
        } catch (Exception e) {
            int failures = consecutiveFailures.incrementAndGet();
            if (failures >= cfg.getFailureThreshold()) {
                circuitOpenUntil = System.currentTimeMillis() + cfg.getCircuitOpenMs();
                consecutiveFailures.set(0);
                log.warn("ollama embedding 连续失败 {} 次，熔断 {} ms: {}", failures, cfg.getCircuitOpenMs(), e.toString());
            }
            throw new IllegalStateException("ollama embedding 调用失败: " + e.getMessage(), e);
        }
    }

    /** 启动探测 /api/tags 是否已安装配置的 embedding 模型 */
    @SuppressWarnings("unchecked")
    public boolean probeModelAvailable() {
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofMillis(cfg.getProbeTimeoutMs()));
            factory.setReadTimeout(Duration.ofMillis(cfg.getProbeTimeoutMs()));
            Map<String, Object> body = RestClient.builder().baseUrl(cfg.getOllamaUrl()).requestFactory(factory).build()
                    .get().uri("/api/tags").retrieve().body(Map.class);
            if (body == null || !(body.get("models") instanceof java.util.List<?> models)) {
                return false;
            }
            return models.stream().anyMatch(m -> m instanceof Map<?, ?> mm
                    && String.valueOf(mm.get("name")).startsWith(cfg.getOllamaModel()));
        } catch (Exception e) {
            log.warn("探测 ollama embedding 模型失败: {}", e.toString());
            return false;
        }
    }
}
