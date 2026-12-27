package com.aireview.kb.retrieve;

public record RetrievedChunk(Long chunkId, Long docId, String docName, String headingPath, String snippet,
                             double vectorScore, double keywordScore, double fusedScore) {
}
