package com.aireview.eval;

import java.util.List;

/**
 * 评测报告。jsonValidRate / issueTypeRecall 仅在 mode=full 时有值（retrieval 模式不调用模型，为 null）。
 */
public record EvalReport(String mode, int cases, double retrievalHitRate, double mrr,
                         Double jsonValidRate, Double issueTypeRecall, long p95LatencyMs,
                         String generatedAt, List<EvalCaseResult> details) {
}
