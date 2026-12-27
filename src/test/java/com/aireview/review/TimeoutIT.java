package com.aireview.review;

import com.aireview.BaseIT;
import com.aireview.review.worker.ReviewCompensationJob;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimeoutIT extends BaseIT {

    @Autowired
    private ReviewCompensationJob compensationJob;

    @Test
    @DisplayName("RUNNING 且超过 expire_at -> 补偿任务置为 TIMEOUT")
    void runningTaskPastExpireBecomesTimeout() {
        LocalDateTime now = LocalDateTime.now();
        ReviewTask task = new ReviewTask();
        task.setTaskId("rv-timeout-4001");
        task.setCodeHash("a".repeat(64));
        task.setLanguage("java");
        task.setState(ReviewState.RUNNING.name());
        task.setAttempt(1);
        task.setPromptVersion("v2");
        task.setCached(0);
        task.setIssueCount(0);
        task.setLatencyMs(0L);
        task.setCreatedAt(now.minusMinutes(5));
        task.setStartedAt(now.minusMinutes(5));
        task.setExpireAt(now.minusMinutes(1));
        taskMapper.insert(task);

        compensationJob.compensateTimeout();

        ReviewTask after = taskMapper.selectOne(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getTaskId, "rv-timeout-4001"));
        assertNotNull(after);
        assertEquals(ReviewState.TIMEOUT.name(), after.getState());
        assertNotNull(after.getFinishedAt());
        assertTrue(after.getErrorMsg() != null && after.getErrorMsg().startsWith("TIMEOUT"));
    }

    @Test
    @DisplayName("PENDING 超过 5 分钟未执行 -> FAILED(REQUEUE_TIMEOUT)")
    void stuckPendingBecomesFailed() {
        LocalDateTime now = LocalDateTime.now();
        ReviewTask task = new ReviewTask();
        task.setTaskId("rv-pending-4002");
        task.setCodeHash("b".repeat(64));
        task.setLanguage("java");
        task.setState(ReviewState.PENDING.name());
        task.setAttempt(0);
        task.setPromptVersion("v2");
        task.setCached(0);
        task.setIssueCount(0);
        task.setLatencyMs(0L);
        task.setCreatedAt(now.minusMinutes(10));
        taskMapper.insert(task);

        compensationJob.compensateStuckPending();

        ReviewTask after = taskMapper.selectOne(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getTaskId, "rv-pending-4002"));
        assertNotNull(after);
        assertEquals(ReviewState.FAILED.name(), after.getState());
        assertTrue(after.getErrorMsg() != null && after.getErrorMsg().startsWith("REQUEUE_TIMEOUT"));
    }

    @Test
    @DisplayName("未超时的 RUNNING 任务不会被误处理")
    void freshRunningTaskIsKept() {
        LocalDateTime now = LocalDateTime.now();
        ReviewTask task = new ReviewTask();
        task.setTaskId("rv-running-4003");
        task.setCodeHash("c".repeat(64));
        task.setLanguage("java");
        task.setState(ReviewState.RUNNING.name());
        task.setAttempt(1);
        task.setPromptVersion("v2");
        task.setCached(0);
        task.setIssueCount(0);
        task.setLatencyMs(0L);
        task.setCreatedAt(now);
        task.setStartedAt(now);
        task.setExpireAt(now.plusMinutes(2));
        taskMapper.insert(task);

        compensationJob.compensateTimeout();

        ReviewTask after = taskMapper.selectOne(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getTaskId, "rv-running-4003"));
        assertEquals(ReviewState.RUNNING.name(), after.getState());
    }
}
