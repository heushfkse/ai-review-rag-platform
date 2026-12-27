package com.aireview.review.service;

import java.util.List;

public record EngineOutcome(ReviewResultDto result, List<CitationDto> citations, boolean degraded,
                            boolean ruleFallback, int maskedCount, long llmMillis, String promptVersion) {
}
