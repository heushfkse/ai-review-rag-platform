package com.aireview.review.service;

import java.time.LocalDateTime;

public record ReviewListItem(String taskId, String state, boolean cached, String promptVersion,
                             int issueCount, long latencyMs, LocalDateTime createdAt) {
}
