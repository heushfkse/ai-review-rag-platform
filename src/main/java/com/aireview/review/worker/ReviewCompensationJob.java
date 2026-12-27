package com.aireview.review.worker;

import com.aireview.config.AppProperties;
import com.aireview.review.ReviewState;
import com.aireview.review.ReviewTask;
import com.aireview.review.ReviewTaskMapper;
import com.aireview.review.service.ReviewEngine;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 超时补偿（每 10s）：
 * 1) RUNNING 且 started_at 已过 expire_at -> TIMEOUT，并取消残留的 Future；
 * 2) PENDING 超过 5 分钟仍未执行 -> FAILED(REQUEUE_TIMEOUT)。
 */
@Component
public class ReviewCompensationJob {

    private static final Logger log = LoggerFactory.getLogger(ReviewCompensationJob.class);

    private final ReviewTaskMapper taskMapper;
    private final ReviewEngine engine;
    private final ReviewCodeRegistry codeRegistry;
    private final AppProperties.Review cfg;

    public ReviewCompensationJob(ReviewTaskMapper taskMapper, ReviewEngine engine,
                                 ReviewCodeRegistry codeRegistry, AppProperties props) {
        this.taskMapper = taskMapper;
        this.engine = engine;
        this.codeRegistry = codeRegistry;
        this.cfg = props.getReview();
    }

    @Scheduled(fixedDelay = 10_000L, initialDelay = 15_000L)
    public void compensate() {
        compensateTimeout();
        compensateStuckPending();
    }

    public int compensateTimeout() {
        LocalDateTime now = LocalDateTime.now();
        List<ReviewTask> running = taskMapper.selectList(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getState, ReviewState.RUNNING.name())
                .isNotNull(ReviewTask::getExpireAt)
                .lt(ReviewTask::getExpireAt, now));
        int count = 0;
        for (ReviewTask task : running) {
            ReviewTask patch = new ReviewTask();
            patch.setState(ReviewState.TIMEOUT.name());
            patch.setErrorMsg("TIMEOUT: 超过 " + cfg.getTimeoutMs() + "ms 未完成");
            patch.setFinishedAt(now);
            int rows = taskMapper.update(patch, Wrappers.<ReviewTask>lambdaUpdate()
                    .eq(ReviewTask::getTaskId, task.getTaskId())
                    .eq(ReviewTask::getState, ReviewState.RUNNING.name()));
            if (rows > 0) {
                engine.cancel(task.getTaskId());
                codeRegistry.remove(task.getTaskId());
                count++;
                log.warn("taskId={} 执行超时，已置为 TIMEOUT", task.getTaskId());
            }
        }
        return count;
    }

    public int compensateStuckPending() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime threshold = now.minusSeconds(cfg.getPendingTimeoutSeconds());
        List<ReviewTask> pending = taskMapper.selectList(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getState, ReviewState.PENDING.name())
                .lt(ReviewTask::getCreatedAt, threshold));
        int count = 0;
        for (ReviewTask task : pending) {
            ReviewTask patch = new ReviewTask();
            patch.setState(ReviewState.FAILED.name());
            patch.setErrorMsg("REQUEUE_TIMEOUT: 排队超过 " + cfg.getPendingTimeoutSeconds() + "s 未执行");
            patch.setFinishedAt(now);
            int rows = taskMapper.update(patch, Wrappers.<ReviewTask>lambdaUpdate()
                    .eq(ReviewTask::getTaskId, task.getTaskId())
                    .eq(ReviewTask::getState, ReviewState.PENDING.name()));
            if (rows > 0) {
                codeRegistry.remove(task.getTaskId());
                count++;
                log.warn("taskId={} 排队超时，已置为 FAILED(REQUEUE_TIMEOUT)", task.getTaskId());
            }
        }
        return count;
    }
}
