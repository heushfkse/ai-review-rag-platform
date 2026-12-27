package com.aireview.review;

import com.aireview.BaseIT;
import com.aireview.review.controller.ReviewSubmitRequest;
import com.aireview.review.service.SubmitResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheHitIT extends BaseIT {

    private static final String CODE = """
            public class B {
                public void run() {
                    String password = "Root@123456";
                    System.out.println(password);
                }
            }
            """;

    @Test
    @DisplayName("同代码不同 key -> 第二次命中 Redis 结果缓存（cached=true 且不再调用模型）")
    void secondSubmitHitsCache() {
        ReviewSubmitRequest request = new ReviewSubmitRequest(CODE, "java", null, "v2");

        SubmitResult first = reviewService.submit(request, "cache-key-2001");
        assertFalse(first.cached(), "首次提交不应命中缓存");
        awaitTerminal(first.taskId(), 15_000);
        int callsAfterFirst = StubLlmConfig.CALLS.get();
        assertTrue(callsAfterFirst >= 1, "首次应真实调用模型（stub）");

        SubmitResult second = reviewService.submit(request, "cache-key-2002");
        assertEquals("SUCCESS", second.state());
        assertTrue(second.cached(), "相同 codeHash+promptVersion 应命中结果缓存");
        assertEquals(callsAfterFirst, StubLlmConfig.CALLS.get(), "命中缓存不应再调用模型");

        var detail = reviewService.detail(second.taskId());
        assertEquals(1, detail.issueCount());
        assertEquals(40, detail.result().getScore());
    }
}
