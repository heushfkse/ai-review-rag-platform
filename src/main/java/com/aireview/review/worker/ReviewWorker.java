package com.aireview.review.worker;

import com.aireview.config.AppProperties;
import com.aireview.observability.MetricsRecorder;
import com.aireview.review.ReviewCitation;
import com.aireview.review.ReviewCitationMapper;
import com.aireview.review.ReviewState;
import com.aireview.review.ReviewTask;
import com.aireview.review.ReviewTaskMapper;
import com.aireview.review.TaskStateMachine;
import com.aireview.review.service.CitationDto;
import com.aireview.review.service.EngineOutcome;
import com.aireview.review.service.ReviewEngine;
import com.aireview.review.service.ReviewResultDto;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 任务执行者：CAS 抢占（PENDING -> RUNNING）后跑引擎，最后按状态机落库。
 * CAS 保证同一任务不会被重复执行（多线程 / 多实例都成立）。
 */
@Component
public class ReviewWorker {

    private static final Logger log = LoggerFactory.getLogger(ReviewWorker.class);

    public static final String CACHE_KEY_PREFIX = "review:cache:";

    private final ReviewTaskMapper taskMapper;
    private final ReviewCitationMapper citationMapper;
    private final ReviewEngine engine;
    private final ReviewCodeRegistry codeRegistry;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties.Review cfg;
    private final MetricsRecorder metrics;

    public ReviewWorker(ReviewTaskMapper taskMapper, ReviewCitationMapper citationMapper, ReviewEngine engine,
                        ReviewCodeRegistry codeRegistry, StringRedisTemplate redisTemplate, ObjectMapper objectMapper,
                        AppProperties props, MetricsRecorder metrics) {
        this.taskMapper = taskMapper;
        this.citationMapper = citationMapper;
        this.engine = engine;
        this.codeRegistry = codeRegistry;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.cfg = props.getReview();
        this.metrics = metrics;
    }

    public void handle(String taskId) {
        String code = codeRegistry.get(taskId);
        if (code == null) {
            markFailed(taskId, "CODE_LOST: 任务代码已丢失（进程重启）");
            return;
        }
        if (!casStart(taskId)) {
            log.info("taskId={} 抢占失败（已被其它线程执行或状态非 PENDING），跳过", taskId);
            return;
        }
        ReviewTask task = taskMapper.selectOne(Wrappers.<ReviewTask>lambdaQuery().eq(ReviewTask::getTaskId, taskId));
        EngineOutcome outcome;
        try {
            outcome = engine.execute(taskId, code, task.getLanguage(), task.getKbId(), task.getPromptVersion());
        } catch (Exception e) {
            log.error("taskId={} 执行异常", taskId, e);
            markFailed(taskId, "INTERNAL: " + e.getMessage());
            return;
        }
        persistSuccess(task, outcome);
    }

    /** PENDING -> RUNNING，返回 false 表示没抢到 */
    public boolean casStart(String taskId) {
        LocalDateTime now = LocalDateTime.now();
        int rows = taskMapper.update(null, Wrappers.<ReviewTask>lambdaUpdate()
                .eq(ReviewTask::getTaskId, taskId)
                .eq(ReviewTask::getState, ReviewState.PENDING.name())
                .set(ReviewTask::getState, ReviewState.RUNNING.name())
                .set(ReviewTask::getStartedAt, now)
                .set(ReviewTask::getExpireAt, now.plusSeconds(cfg.getTimeoutMs() / 1000 + 5))
                .setSql("attempt = attempt + 1"));
        return rows > 0;
    }

    public void persistSuccess(ReviewTask task, EngineOutcome outcome) {
        TaskStateMachine.assertTransition(ReviewState.RUNNING, ReviewState.SUCCESS);
        String json;
        try {
            json = objectMapper.writeValueAsString(outcome.result());
        } catch (Exception e) {
            markFailed(task.getTaskId(), "SERIALIZE_FAIL: " + e.getMessage());
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        long latency = task.getStartedAt() == null ? 0 : java.time.Duration.between(task.getStartedAt(), now).toMillis();
        ReviewTask patch = new ReviewTask();
        patch.setState(ReviewState.SUCCESS.name());
        patch.setResultJson(json);
        patch.setIssueCount(outcome.result().getIssues() == null ? 0 : outcome.result().getIssues().size());
        patch.setLatencyMs(latency);
        patch.setFinishedAt(now);
        patch.setModel(cfg.getModel());
        patch.setErrorMsg("");
        int rows = taskMapper.update(patch, Wrappers.<ReviewTask>lambdaUpdate()
                .eq(ReviewTask::getTaskId, task.getTaskId())
                .eq(ReviewTask::getState, ReviewState.RUNNING.name()));
        if (rows == 0) {
            log.warn("taskId={} 状态已被取消/超时，放弃写入结果", task.getTaskId());
            codeRegistry.remove(task.getTaskId());
            return;
        }
        saveCitations(task.getTaskId(), outcome.citations());
        cachePut(task.getCodeHash(), task.getPromptVersion(), json);
        codeRegistry.remove(task.getTaskId());
        metrics.onReviewSuccess();
        log.info("taskId={} 落库成功 state=SUCCESS issues={} latency={}ms degraded={}",
                task.getTaskId(), patch.getIssueCount(), latency, outcome.degraded());
    }

    public void markFailed(String taskId, String reason) {
        ReviewTask patch = new ReviewTask();
        patch.setState(ReviewState.FAILED.name());
        patch.setErrorMsg(truncate(reason));
        patch.setFinishedAt(LocalDateTime.now());
        taskMapper.update(patch, Wrappers.<ReviewTask>lambdaUpdate()
                .eq(ReviewTask::getTaskId, taskId)
                .in(ReviewTask::getState, ReviewState.PENDING.name(), ReviewState.RUNNING.name()));
        codeRegistry.remove(taskId);
        metrics.onReviewFailed();
        log.warn("taskId={} 置为 FAILED: {}", taskId, reason);
    }

    public void saveCitations(String taskId, List<CitationDto> citations) {
        citationMapper.delete(Wrappers.<ReviewCitation>lambdaQuery().eq(ReviewCitation::getTaskId, taskId));
        if (citations == null) {
            return;
        }
        for (CitationDto dto : citations) {
            ReviewCitation row = new ReviewCitation();
            row.setTaskId(taskId);
            row.setChunkId(dto.getChunkId());
            row.setDocId(dto.getDocId());
            row.setScore(dto.getScore() == null ? 0d : dto.getScore());
            row.setRankNo(dto.getRankNo() == null ? 0 : dto.getRankNo());
            citationMapper.insert(row);
        }
    }

    public void saveCitationsFromJson(String taskId, String resultJson) {
        try {
            ReviewResultDto result = objectMapper.readValue(resultJson, ReviewResultDto.class);
            saveCitations(taskId, result.getCitations());
        } catch (Exception e) {
            log.warn("taskId={} 缓存结果中的引用解析失败: {}", taskId, e.getMessage());
        }
    }

    public void cachePut(String codeHash, String promptVersion, String json) {
        try {
            redisTemplate.opsForValue().set(cacheKey(codeHash, promptVersion), json,
                    cfg.getCacheTtlSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写审查结果缓存失败: {}", e.getMessage());
        }
    }

    public static String cacheKey(String codeHash, String promptVersion) {
        return CACHE_KEY_PREFIX + codeHash + ":" + promptVersion;
    }

    private String truncate(String msg) {
        if (msg == null) {
            return "";
        }
        return msg.length() <= 480 ? msg : msg.substring(0, 480);
    }
}
