package com.aireview.review.service;

import com.aireview.common.BizException;
import com.aireview.common.ErrorCode;
import com.aireview.common.HashUtils;
import com.aireview.common.PageResult;
import com.aireview.config.AppProperties;
import com.aireview.config.ExecutorConfig;
import com.aireview.observability.MetricsRecorder;
import com.aireview.review.ReviewCitation;
import com.aireview.review.ReviewCitationMapper;
import com.aireview.review.ReviewState;
import com.aireview.review.ReviewTask;
import com.aireview.review.ReviewTaskMapper;
import com.aireview.review.TaskStateMachine;
import com.aireview.review.controller.ReviewSubmitRequest;
import com.aireview.review.worker.ReviewCodeRegistry;
import com.aireview.review.worker.ReviewWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

/**
 * 审查任务的生命周期入口：幂等 → 结果缓存 → 落库 PENDING → 提交线程池。
 */
@Service
public class ReviewService {

    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);

    private final ReviewTaskMapper taskMapper;
    private final ReviewCitationMapper citationMapper;
    private final ReviewWorker worker;
    private final ReviewEngine engine;
    private final ReviewCodeRegistry codeRegistry;
    private final ReviewPromptBuilder promptBuilder;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties.Review cfg;
    private final MetricsRecorder metrics;
    private final ThreadPoolTaskExecutor reviewExecutor;

    public ReviewService(ReviewTaskMapper taskMapper, ReviewCitationMapper citationMapper, ReviewWorker worker,
                         ReviewEngine engine, ReviewCodeRegistry codeRegistry, ReviewPromptBuilder promptBuilder,
                         StringRedisTemplate redisTemplate, ObjectMapper objectMapper, AppProperties props,
                         MetricsRecorder metrics,
                         @Qualifier(ExecutorConfig.REVIEW_EXECUTOR) ThreadPoolTaskExecutor reviewExecutor) {
        this.taskMapper = taskMapper;
        this.citationMapper = citationMapper;
        this.worker = worker;
        this.engine = engine;
        this.codeRegistry = codeRegistry;
        this.promptBuilder = promptBuilder;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.cfg = props.getReview();
        this.metrics = metrics;
        this.reviewExecutor = reviewExecutor;
    }

    public SubmitResult submit(ReviewSubmitRequest request, String idempotencyKey) {
        String code = request.code();
        if (code == null || code.isBlank()) {
            throw BizException.badRequest("code 不能为空");
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            ReviewTask existing = findByKey(idempotencyKey.strip());
            if (existing != null) {
                log.info("幂等命中 idempotencyKey={} taskId={} state={}", idempotencyKey, existing.getTaskId(), existing.getState());
                return new SubmitResult(existing.getTaskId(), existing.getState(), existing.getCached() != null && existing.getCached() == 1);
            }
        }
        String language = request.language() == null || request.language().isBlank() ? "java" : request.language().strip().toLowerCase();
        String version = promptBuilder.supports(request.promptVersion()) ? request.promptVersion() : cfg.getPromptVersion();
        String codeHash = HashUtils.sha256(code);
        String cacheKey = ReviewWorker.cacheKey(codeHash, version);

        String cachedJson = cacheGet(cacheKey);
        if (cachedJson != null) {
            metrics.onCacheHit();
            ReviewTask task = baseTask(codeHash, language, request.kbId(), version, idempotencyKey);
            task.setState(ReviewState.SUCCESS.name());
            task.setCached(1);
            task.setResultJson(cachedJson);
            task.setIssueCount(countIssues(cachedJson));
            task.setLatencyMs(0L);
            task.setModel(cfg.getModel());
            task.setFinishedAt(LocalDateTime.now());
            if (!insertTask(task, idempotencyKey)) {
                ReviewTask existing = findByKey(idempotencyKey);
                return new SubmitResult(existing.getTaskId(), existing.getState(), true);
            }
            worker.saveCitationsFromJson(task.getTaskId(), cachedJson);
            log.info("结果缓存命中 taskId={} codeHash={} version={}（未调用模型）", task.getTaskId(),
                    codeHash.substring(0, 12), version);
            return new SubmitResult(task.getTaskId(), ReviewState.SUCCESS.name(), true);
        }
        metrics.onCacheMiss();
        metrics.onReviewSubmitted();

        ReviewTask task = baseTask(codeHash, language, request.kbId(), version, idempotencyKey);
        task.setState(ReviewState.PENDING.name());
        if (!insertTask(task, idempotencyKey)) {
            ReviewTask existing = findByKey(idempotencyKey);
            return new SubmitResult(existing.getTaskId(), existing.getState(), false);
        }
        codeRegistry.put(task.getTaskId(), code);
        try {
            reviewExecutor.execute(() -> worker.handle(task.getTaskId()));
        } catch (RejectedExecutionException e) {
            worker.markFailed(task.getTaskId(), "BUSY: 审查队列已满（core=" + cfg.getPoolCore()
                    + ", max=" + cfg.getPoolMax() + ", queue=" + cfg.getPoolQueue() + "）");
            return new SubmitResult(task.getTaskId(), ReviewState.FAILED.name(), false);
        }
        log.info("提交审查任务 taskId={} language={} kbId={} version={} codeHash={}",
                task.getTaskId(), language, request.kbId(), version, codeHash.substring(0, 12));
        return new SubmitResult(task.getTaskId(), ReviewState.PENDING.name(), false);
    }

    public ReviewDetailResult detail(String taskId) {
        ReviewTask task = requireTask(taskId);
        ReviewResultDto result = null;
        if (task.getResultJson() != null && !task.getResultJson().isBlank()) {
            try {
                result = objectMapper.readValue(task.getResultJson(), ReviewResultDto.class);
            } catch (Exception e) {
                log.warn("taskId={} result_json 解析失败: {}", taskId, e.getMessage());
            }
        }
        if (task.getState().equals(ReviewState.SUCCESS.name())) {
            List<ReviewCitation> citations = citationMapper.selectList(Wrappers.<ReviewCitation>lambdaQuery()
                    .eq(ReviewCitation::getTaskId, taskId).orderByAsc(ReviewCitation::getRankNo));
            if (result != null && !citations.isEmpty()) {
                List<CitationDto> dtos = new ArrayList<>();
                for (ReviewCitation c : citations) {
                    dtos.add(new CitationDto(c.getChunkId(), c.getDocId(), null, null, c.getScore(), c.getRankNo()));
                }
                result.setCitations(dtos);
            }
        }
        return new ReviewDetailResult(task.getTaskId(), task.getState(), task.getCached() != null && task.getCached() == 1,
                task.getAttempt() == null ? 0 : task.getAttempt(), task.getPromptVersion(), task.getModel(),
                task.getLanguage(), task.getKbId(), task.getIssueCount() == null ? 0 : task.getIssueCount(),
                task.getLatencyMs() == null ? 0 : task.getLatencyMs(), task.getErrorMsg(),
                task.getCreatedAt(), task.getStartedAt(), task.getFinishedAt(), result);
    }

    public void cancel(String taskId) {
        ReviewTask task = requireTask(taskId);
        ReviewState from = ReviewState.valueOf(task.getState());
        if (from.terminal()) {
            throw new BizException(ErrorCode.CONFLICT, "任务已结束（" + from + "），无法取消");
        }
        TaskStateMachine.assertTransition(from, ReviewState.CANCELLED);
        ReviewTask patch = new ReviewTask();
        patch.setState(ReviewState.CANCELLED.name());
        patch.setErrorMsg("CANCELLED: 用户主动取消");
        patch.setFinishedAt(LocalDateTime.now());
        int rows = taskMapper.update(patch, Wrappers.<ReviewTask>lambdaUpdate()
                .eq(ReviewTask::getTaskId, taskId)
                .eq(ReviewTask::getState, from.name()));
        if (rows == 0) {
            throw new BizException(ErrorCode.CONFLICT, "任务状态已被并发修改，请重试");
        }
        engine.cancel(taskId);
        codeRegistry.remove(taskId);
        log.info("taskId={} 已取消（原状态 {}）", taskId, from);
    }

    public PageResult<ReviewListItem> list(String state, int page, int size) {
        Page<ReviewTask> p = new Page<>(Math.max(1, page), Math.max(1, Math.min(size, 100)));
        var wrapper = Wrappers.<ReviewTask>lambdaQuery();
        if (state != null && !state.isBlank()) {
            wrapper.eq(ReviewTask::getState, state.toUpperCase());
        }
        wrapper.orderByDesc(ReviewTask::getId);
        Page<ReviewTask> result = taskMapper.selectPage(p, wrapper);
        List<ReviewListItem> items = result.getRecords().stream()
                .map(t -> new ReviewListItem(t.getTaskId(), t.getState(), t.getCached() != null && t.getCached() == 1,
                        t.getPromptVersion(), t.getIssueCount() == null ? 0 : t.getIssueCount(),
                        t.getLatencyMs() == null ? 0 : t.getLatencyMs(), t.getCreatedAt()))
                .toList();
        return new PageResult<>(result.getTotal(), result.getCurrent(), result.getSize(), items);
    }

    public ReviewTask requireTask(String taskId) {
        ReviewTask task = taskMapper.selectOne(Wrappers.<ReviewTask>lambdaQuery().eq(ReviewTask::getTaskId, taskId));
        if (task == null) {
            throw BizException.notFound("任务不存在: " + taskId);
        }
        return task;
    }

    private ReviewTask findByKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return taskMapper.selectOne(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getIdempotencyKey, idempotencyKey.strip()).last("limit 1"));
    }

    private boolean insertTask(ReviewTask task, String idempotencyKey) {
        try {
            taskMapper.insert(task);
            return true;
        } catch (DuplicateKeyException e) {
            ReviewTask existing = findByKey(idempotencyKey);
            if (existing != null) {
                log.info("幂等键并发生成冲突，复用已有任务 taskId={}", existing.getTaskId());
                return false;
            }
            throw new BizException(ErrorCode.CONFLICT, "任务号冲突，请重试");
        }
    }

    private ReviewTask baseTask(String codeHash, String language, Long kbId, String version, String idempotencyKey) {
        ReviewTask task = new ReviewTask();
        task.setTaskId(newTaskId());
        task.setIdempotencyKey(idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.strip());
        task.setCodeHash(codeHash);
        task.setLanguage(language);
        task.setKbId(kbId);
        task.setAttempt(0);
        task.setPromptVersion(version);
        task.setModel(cfg.getModel());
        task.setCached(0);
        task.setIssueCount(0);
        task.setLatencyMs(0L);
        task.setCreatedAt(LocalDateTime.now());
        return task;
    }

    private String newTaskId() {
        return "rv" + System.currentTimeMillis() + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private String cacheGet(String key) {
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("读取审查结果缓存失败（忽略，按未命中处理）: {}", e.getMessage());
            return null;
        }
    }

    private int countIssues(String json) {
        try {
            ReviewResultDto result = objectMapper.readValue(json, ReviewResultDto.class);
            return result.getIssues() == null ? 0 : result.getIssues().size();
        } catch (Exception e) {
            return 0;
        }
    }
}
