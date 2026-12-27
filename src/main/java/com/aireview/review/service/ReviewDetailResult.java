package com.aireview.review.service;

import java.time.LocalDateTime;

public record ReviewDetailResult(String taskId, String state, boolean cached, int attempt,
                                 String promptVersion, String model, String language, Long kbId,
                                 int issueCount, long latencyMs, String errorMsg,
                                 LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime finishedAt,
                                 ReviewResultDto result) {
}
