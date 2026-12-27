package com.aireview.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 业务指标统一出口：Micrometer 计数器 + 少量需要跨请求聚合的原子计数。
 */
@Component
public class MetricsRecorder {

    private final MeterRegistry registry;

    private final Counter reviewSubmitted;
    private final Counter reviewSuccess;
    private final Counter reviewFailed;
    private final Counter cacheHit;
    private final Counter cacheMiss;
    private final Counter degraded;
    private final Counter llmCalls;
    private final Counter llmRetries;
    private final Counter ruleFallback;
    private final Counter embeddingFallback;
    private final Counter dimensionMismatch;
    private final Timer llmTimer;
    private final Timer retrievalTimer;

    /** 进程内累计降级次数（任务级，含检索降级与模型降级） */
    private final AtomicLong degradedTotal = new AtomicLong();
    private final AtomicLong embeddingFallbackTotal = new AtomicLong();
    private final AtomicLong dimensionSkippedTotal = new AtomicLong();

    public MetricsRecorder(MeterRegistry registry) {
        this.registry = registry;
        this.reviewSubmitted = counter("aireview.review.submitted");
        this.reviewSuccess = counter("aireview.review.success");
        this.reviewFailed = counter("aireview.review.failed");
        this.cacheHit = counter("aireview.review.cache.hit");
        this.cacheMiss = counter("aireview.review.cache.miss");
        this.degraded = counter("aireview.review.degraded");
        this.llmCalls = counter("aireview.llm.calls");
        this.llmRetries = counter("aireview.llm.retry");
        this.ruleFallback = counter("aireview.llm.rule.fallback");
        this.embeddingFallback = counter("aireview.embedding.fallback");
        this.dimensionMismatch = counter("aireview.retrieval.dim.mismatch");
        this.llmTimer = Timer.builder("aireview.llm.latency").register(registry);
        this.retrievalTimer = Timer.builder("aireview.retrieval.latency").register(registry);
    }

    private Counter counter(String name) {
        return Counter.builder(name).register(registry);
    }

    public void onReviewSubmitted() {
        reviewSubmitted.increment();
    }

    public void onReviewSuccess() {
        reviewSuccess.increment();
    }

    public void onReviewFailed() {
        reviewFailed.increment();
    }

    public void onCacheHit() {
        cacheHit.increment();
    }

    public void onCacheMiss() {
        cacheMiss.increment();
    }

    public void onDegraded() {
        degraded.increment();
        degradedTotal.incrementAndGet();
    }

    public void onLlmCall(long millis) {
        llmCalls.increment();
        llmTimer.record(millis, TimeUnit.MILLISECONDS);
    }

    public void onLlmRetry() {
        llmRetries.increment();
    }

    public void onRuleFallback() {
        ruleFallback.increment();
        degraded.increment();
        degradedTotal.incrementAndGet();
    }

    public void onEmbeddingFallback() {
        embeddingFallback.increment();
        embeddingFallbackTotal.incrementAndGet();
    }

    public void onDimensionMismatch(int skipped) {
        if (skipped > 0) {
            dimensionMismatch.increment(skipped);
            dimensionSkippedTotal.addAndGet(skipped);
        }
    }

    public void onRetrieval(long millis) {
        retrievalTimer.record(millis, TimeUnit.MILLISECONDS);
    }

    public long degradedTotal() {
        return degradedTotal.get();
    }

    public long embeddingFallbackTotal() {
        return embeddingFallbackTotal.get();
    }

    public long dimensionSkippedTotal() {
        return dimensionSkippedTotal.get();
    }

    public double cacheHitCount() {
        return cacheHit.count();
    }

    public double cacheMissCount() {
        return cacheMiss.count();
    }

    public long llmCallCount() {
        return (long) llmCalls.count();
    }

    public long ruleFallbackCount() {
        return (long) ruleFallback.count();
    }
}
