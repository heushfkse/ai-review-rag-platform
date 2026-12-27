package com.aireview.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private boolean seedDemo = true;

    private Embedding embedding = new Embedding();
    private Chunk chunk = new Chunk();
    private Retrieve retrieve = new Retrieve();
    private Review review = new Review();

    @Data
    public static class Embedding {
        /** auto | ollama | hash */
        private String provider = "auto";
        private String ollamaUrl = "http://127.0.0.1:11434";
        private String ollamaModel = "nomic-embed-text";
        private int timeoutMs = 3000;
        private int probeTimeoutMs = 2000;
        private int failureThreshold = 3;
        private long circuitOpenMs = 30_000L;
        private int hashDim = 384;
    }

    @Data
    public static class Chunk {
        private int targetSize = 600;
        private int overlap = 80;
        private int maxSize = 1200;
        private int minSize = 30;
        private int keywordTopN = 12;
    }

    @Data
    public static class Retrieve {
        private int topK = 5;
        private int candidateMultiplier = 4;
        private int rrfK = 60;
        private double vectorWeight = 0.65;
        private double keywordWeight = 0.35;
        private double minFusedScore = 0.01;
    }

    @Data
    public static class Review {
        private String model = "qwen2.5-coder:1.5b-instruct-q4_0";
        private String promptVersion = "v2";
        private long timeoutMs = 60_000L;
        private int maxRetry = 2;
        private int connectTimeoutMs = 3000;
        private int readTimeoutMs = 90_000;
        private double temperature = 0.1;
        private int maxTokens = 900;
        private int poolCore = 4;
        private int poolMax = 8;
        private int poolQueue = 32;
        private long cacheTtlSeconds = 86_400L;
        private int maxCodeChars = 6000;
        private int pendingTimeoutSeconds = 300;
    }
}
