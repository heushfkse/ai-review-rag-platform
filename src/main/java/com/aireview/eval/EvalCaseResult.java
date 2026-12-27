package com.aireview.eval;

public record EvalCaseResult(String id, String query, boolean hit, int firstHitRank,
                             java.util.List<String> retrievedDocs, boolean jsonValid,
                             double issueTypeRecall, long latencyMs) {
}
