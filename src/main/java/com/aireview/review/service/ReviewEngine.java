package com.aireview.review.service;

import com.aireview.config.AppProperties;
import com.aireview.config.ExecutorConfig;
import com.aireview.kb.chunk.Tokenizer;
import com.aireview.kb.retrieve.HybridRetriever;
import com.aireview.kb.retrieve.RetrievalResult;
import com.aireview.kb.retrieve.RetrievedChunk;
import com.aireview.observability.MetricsRecorder;
import com.aireview.review.ReviewTask;
import com.aireview.review.llm.LlmClient;
import com.aireview.review.llm.LlmException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 两阶段审查引擎：检索团队规范（RAG）→ 脱敏 → 调模型 → 解析；失败按「重试 → 规则兜底」降级。
 * 只做计算，不负责落库（落库与状态流转在 ReviewWorker）。
 */
@Component
public class ReviewEngine {

    private static final Logger log = LoggerFactory.getLogger(ReviewEngine.class);

    private final HybridRetriever retriever;
    private final ReviewPromptBuilder promptBuilder;
    private final ReviewJsonParser jsonParser;
    private final RuleBasedReviewer ruleBasedReviewer;
    private final LlmClient llmClient;
    private final MetricsRecorder metrics;
    private final AppProperties.Retrieve retrieveCfg;
    private final AppProperties.Review reviewCfg;
    private final ThreadPoolTaskExecutor llmExecutor;

    /** taskId -> 正在进行的模型调用，供 cancel 使用 */
    private final Map<String, Future<String>> runningCalls = new ConcurrentHashMap<>();

    public ReviewEngine(HybridRetriever retriever, ReviewPromptBuilder promptBuilder, ReviewJsonParser jsonParser,
                        RuleBasedReviewer ruleBasedReviewer, LlmClient llmClient, MetricsRecorder metrics,
                        AppProperties props,
                        @Qualifier(ExecutorConfig.LLM_EXECUTOR) ThreadPoolTaskExecutor llmExecutor) {
        this.retriever = retriever;
        this.promptBuilder = promptBuilder;
        this.jsonParser = jsonParser;
        this.ruleBasedReviewer = ruleBasedReviewer;
        this.llmClient = llmClient;
        this.metrics = metrics;
        this.retrieveCfg = props.getRetrieve();
        this.reviewCfg = props.getReview();
        this.llmExecutor = llmExecutor;
    }

    public EngineOutcome execute(String taskId, String code, String language, Long kbId, String promptVersion) {
        long start = System.currentTimeMillis();
        RetrievalResult retrieval = null;
        boolean retrievalDegraded = true;
        if (kbId != null) {
            try {
                retrieval = retriever.retrieve(kbId, buildQuery(code), retrieveCfg.getTopK(), taskId);
                retrievalDegraded = retrieval.degraded();
            } catch (Exception e) {
                log.warn("taskId={} 检索失败，按无规范降级: {}", taskId, e.getMessage());
            }
        }
        List<CitationDto> citations = buildCitations(retrieval);
        String evidence = retrieval == null ? "" : HybridRetriever.evidenceText(retrieval.chunks());

        SecretMasker.MaskResult masked = SecretMasker.mask(code);
        if (masked.maskedCount() > 0) {
            log.info("taskId={} 敏感信息脱敏 {} 处", taskId, masked.maskedCount());
        }

        ReviewPromptBuilder.Prompt prompt = promptBuilder.build(promptVersion, language, masked.text(), evidence, retrievalDegraded);
        String model = reviewCfg.getModel();
        String lastError = "UNKNOWN";
        long llmMillis = 0;
        for (int attempt = 0; attempt <= Math.max(0, reviewCfg.getMaxRetry()); attempt++) {
            if (attempt > 0) {
                metrics.onLlmRetry();
                prompt = promptBuilder.strictJson(prompt);
            }
            long llmStart = System.currentTimeMillis();
            try {
                String raw = callWithTimeout(taskId, model, prompt);
                llmMillis = System.currentTimeMillis() - llmStart;
                metrics.onLlmCall(llmMillis);
                log.info("taskId={} promptVersion={} model={} 模型耗时={}ms 输出摘要={}",
                        taskId, prompt.version(), model, llmMillis, preview(raw));
                ReviewResultDto result = jsonParser.parse(raw);
                result.setMaskedCount(masked.maskedCount());
                result.setDegraded(retrievalDegraded);
                if (retrievalDegraded) {
                    result.setDegradedReason("未检索到相关规范，已按通用最佳实践审查");
                }
                result.setCitations(citations);
                if (result.getIssues() == null) {
                    result.setIssues(new ArrayList<>());
                }
                log.info("taskId={} 审查完成 issues={} score={} 检索命中={} 总耗时={}ms",
                        taskId, result.getIssues().size(), result.getScore(),
                        retrieval == null ? 0 : retrieval.hitCount(), System.currentTimeMillis() - start);
                return new EngineOutcome(result, citations, retrievalDegraded, false, masked.maskedCount(),
                        llmMillis, prompt.version());
            } catch (LlmException.LlmUnavailableException e) {
                lastError = "OLLAMA_UNAVAILABLE";
                log.warn("taskId={} Ollama 不可用，直接规则兜底: {}", taskId, e.getMessage());
                break;
            } catch (LlmException.LlmTimeoutException e) {
                lastError = "LLM_TIMEOUT";
                log.warn("taskId={} 模型调用超时，直接规则兜底: {}", taskId, e.getMessage());
                break;
            } catch (LlmException e) {
                lastError = "LLM_ERROR";
                log.warn("taskId={} 第 {} 次模型调用失败: {}", taskId, attempt + 1, e.getMessage());
            } catch (ReviewParseException e) {
                lastError = "PARSE_FAIL";
                log.warn("taskId={} 第 {} 次输出解析失败: {}", taskId, attempt + 1, e.getMessage());
            }
        }

        metrics.onRuleFallback();
        metrics.onDegraded();
        ReviewResultDto result = ruleBasedReviewer.fallback(code, lastError, masked.maskedCount());
        result.setCitations(citations);
        log.warn("taskId={} 走规则兜底 lastError={} issues={}", taskId, lastError, result.getIssues().size());
        return new EngineOutcome(result, citations, true, true, masked.maskedCount(), llmMillis, prompt.version());
    }

    public void cancel(String taskId) {
        Future<String> future = runningCalls.remove(taskId);
        if (future != null && !future.isDone()) {
            future.cancel(true);
            log.info("taskId={} 已取消进行中的模型调用", taskId);
        }
    }

    private String callWithTimeout(String taskId, String model, ReviewPromptBuilder.Prompt prompt) {
        long timeout = Math.max(1000, reviewCfg.getTimeoutMs());
        Future<String> future = null;
        try {
            future = llmExecutor.submit(() -> llmClient.chat(model, prompt.system(), prompt.user()));
            runningCalls.put(taskId, future);
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            if (future != null) {
                future.cancel(true);
            }
            throw new LlmException.LlmTimeoutException("模型调用超过 " + timeout + "ms 已取消");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof LlmException le) {
                throw le;
            }
            throw new LlmException("模型调用失败: " + (cause == null ? e.getMessage() : cause.getMessage()), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (future != null) {
                future.cancel(true);
            }
            throw new LlmException("模型调用被中断", e);
        } finally {
            runningCalls.remove(taskId);
        }
    }

    private List<CitationDto> buildCitations(RetrievalResult retrieval) {
        List<CitationDto> citations = new ArrayList<>();
        if (retrieval == null || retrieval.isEmpty()) {
            return citations;
        }
        int rank = 1;
        for (RetrievedChunk chunk : retrieval.chunks()) {
            citations.add(new CitationDto(chunk.chunkId(), chunk.docId(), chunk.docName(),
                    chunk.headingPath(), chunk.fusedScore(), rank++));
        }
        return citations;
    }

    private String buildQuery(String code) {
        String keywords = Tokenizer.keywords(code, 40).replace(',', ' ');
        if (keywords.isBlank()) {
            return code.length() <= 200 ? code : code.substring(0, 200);
        }
        return keywords;
    }

    private String preview(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }
}
