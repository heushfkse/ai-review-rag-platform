package com.aireview.review;

import com.aireview.BaseIT;
import com.aireview.review.controller.ReviewSubmitRequest;
import com.aireview.review.service.SubmitResult;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class IdempotencyIT extends BaseIT {

    private static final String CODE = """
            public class A {
                public String find(String name) {
                    String sql = "select * from t_user where name='" + name + "'";
                    return sql;
                }
            }
            """;

    @Test
    @DisplayName("相同 IdempotencyKey 提交两次 -> 同一个 taskId 且只有一条任务")
    void sameIdempotencyKeyReturnsSameTask() {
        ReviewSubmitRequest request = new ReviewSubmitRequest(CODE, "java", null, "v2");

        SubmitResult first = reviewService.submit(request, "idem-key-1001");
        SubmitResult second = reviewService.submit(request, "idem-key-1001");

        assertEquals(first.taskId(), second.taskId(), "同一幂等键必须复用任务号");
        long count = taskMapper.selectCount(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getIdempotencyKey, "idem-key-1001"));
        assertEquals(1L, count, "幂等键只能落一条任务");

        assertEquals("SUCCESS", awaitTerminal(first.taskId(), 15_000).state());
    }

    @Test
    @DisplayName("不同 IdempotencyKey 提交同一份代码 -> 两个独立任务")
    void differentKeyCreatesNewTask() {
        ReviewSubmitRequest request = new ReviewSubmitRequest(CODE, "java", null, "v2");
        SubmitResult first = reviewService.submit(request, "idem-key-1002");
        SubmitResult second = reviewService.submit(request, "idem-key-1003");

        assertNotEquals(first.taskId(), second.taskId());
        assertEquals(2L, taskMapper.selectCount(Wrappers.<ReviewTask>lambdaQuery()
                .in(ReviewTask::getIdempotencyKey, "idem-key-1002", "idem-key-1003")));
    }
}
