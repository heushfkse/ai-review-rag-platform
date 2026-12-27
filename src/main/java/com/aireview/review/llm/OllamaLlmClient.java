package com.aireview.review.llm;

import com.aireview.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Ollama /api/chat（stream=false）。连接 3s / 读 90s 可配。
 */
@Component
public class OllamaLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaLlmClient.class);

    private final RestClient client;
    private final AppProperties.Review cfg;
    private final AppProperties.Embedding embeddingCfg;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

    public OllamaLlmClient(AppProperties props) {
        this.cfg = props.getReview();
        this.embeddingCfg = props.getEmbedding();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(cfg.getConnectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(cfg.getReadTimeoutMs()));
        this.client = RestClient.builder().baseUrl(props.getEmbedding().getOllamaUrl()).requestFactory(factory).build();
    }

    @SuppressWarnings("unchecked")
    @Override
    public String chat(String model, String systemPrompt, String userPrompt) {
        Map<String, Object> body = Map.of(
                "model", model,
                "stream", false,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)),
                "options", Map.of(
                        "temperature", cfg.getTemperature(),
                        "num_predict", cfg.getMaxTokens()));
        long start = System.currentTimeMillis();
        try {
            // 新版 Ollama 可能返回 application/octet-stream，按字符串取回后用 Jackson 解析
            String raw = client.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            if (raw == null || raw.isBlank()) {
                throw new LlmException("ollama /api/chat 返回为空");
            }
            Map<String, Object> response = objectMapper.readValue(raw, Map.class);
            if (!(response.get("message") instanceof Map<?, ?> message)) {
                throw new LlmException("ollama /api/chat 返回结构异常: " + preview(raw));
            }
            Object content = message.get("content");
            String text = content == null ? "" : String.valueOf(content);
            log.info("ollama chat 完成 model={} 耗时={}ms 输出长度={}", model, System.currentTimeMillis() - start, text.length());
            return text;
        } catch (ResourceAccessException e) {
            Throwable root = e.getCause();
            if (root instanceof SocketTimeoutException) {
                throw new LlmException.LlmTimeoutException("ollama 读超时: " + e.getMessage());
            }
            throw new LlmException.LlmUnavailableException("ollama 不可用: " + e.getMessage(), e);
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("ollama 调用失败: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean available() {
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofMillis(embeddingCfg.getProbeTimeoutMs()));
            factory.setReadTimeout(Duration.ofMillis(embeddingCfg.getProbeTimeoutMs()));
            RestClient.builder().baseUrl(embeddingCfg.getOllamaUrl()).requestFactory(factory).build()
                    .get().uri("/api/tags").retrieve().body(Map.class);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String preview(String text) {
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }
}
