package com.aireview.review.controller;

import com.aireview.common.ApiResponse;
import com.aireview.common.PageResult;
import com.aireview.config.ExecutorConfig;
import com.aireview.review.ReviewState;
import com.aireview.review.ReviewTask;
import com.aireview.review.service.ReviewDetailResult;
import com.aireview.review.service.ReviewListItem;
import com.aireview.review.service.ReviewService;
import com.aireview.review.service.SubmitResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.Map;

@Tag(name = "代码审查")
@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

    private static final long SSE_TIMEOUT_MS = 180_000L;
    private static final long HEARTBEAT_MS = 30_000L;

    private final ReviewService reviewService;
    private final ThreadPoolTaskExecutor streamExecutor;

    public ReviewController(ReviewService reviewService,
                            @Qualifier(ExecutorConfig.STREAM_EXECUTOR) ThreadPoolTaskExecutor streamExecutor) {
        this.reviewService = reviewService;
        this.streamExecutor = streamExecutor;
    }

    @Operation(summary = "提交审查任务（异步，202）")
    @PostMapping
    public ResponseEntity<ApiResponse<SubmitResult>> submit(
            @Valid @RequestBody ReviewSubmitRequest request,
            @RequestHeader(value = "IdempotencyKey", required = false) String idempotencyKey) {
        SubmitResult result = reviewService.submit(request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(result));
    }

    @Operation(summary = "任务详情（含 issues 与 citations）")
    @GetMapping("/{taskId}")
    public ApiResponse<ReviewDetailResult> detail(@PathVariable String taskId) {
        return ApiResponse.ok(reviewService.detail(taskId));
    }

    @Operation(summary = "任务列表")
    @GetMapping
    public ApiResponse<PageResult<ReviewListItem>> list(@RequestParam(required = false) String state,
                                                        @RequestParam(defaultValue = "1") int page,
                                                        @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(reviewService.list(state, page, size));
    }

    @Operation(summary = "取消任务")
    @PostMapping("/{taskId}/cancel")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable String taskId) {
        reviewService.cancel(taskId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", taskId);
        data.put("state", ReviewState.CANCELLED.name());
        return ApiResponse.ok(data);
    }

    @Operation(summary = "SSE 订阅：先推 state，再推最终 result")
    @GetMapping(value = "/{taskId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String taskId) {
        ReviewTask task = reviewService.requireTask(taskId);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        String initialState = task.getState();
        streamExecutor.execute(() -> {
            try {
                emitter.send(SseEmitter.event().name("state")
                        .data(Map.of("taskId", taskId, "state", initialState)));
                long deadline = System.currentTimeMillis() + SSE_TIMEOUT_MS - 5_000L;
                long lastHeartbeat = System.currentTimeMillis();
                while (System.currentTimeMillis() < deadline) {
                    ReviewDetailResult detail = reviewService.detail(taskId);
                    if (ReviewState.valueOf(detail.state()).terminal()) {
                        emitter.send(SseEmitter.event().name("state")
                                .data(Map.of("taskId", taskId, "state", detail.state())));
                        emitter.send(SseEmitter.event().name("result").data(detail));
                        emitter.complete();
                        return;
                    }
                    if (System.currentTimeMillis() - lastHeartbeat >= HEARTBEAT_MS) {
                        emitter.send(SseEmitter.event().comment("heartbeat"));
                        lastHeartbeat = System.currentTimeMillis();
                    }
                    Thread.sleep(400L);
                }
                emitter.send(SseEmitter.event().name("result").data(reviewService.detail(taskId)));
                emitter.complete();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                emitter.completeWithError(e);
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }
}
