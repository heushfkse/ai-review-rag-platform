package com.aireview.kb.controller;

import com.aireview.kb.retrieve.RetrievedChunk;

import java.util.List;

public record SearchResponse(String query, int topK, boolean degraded, long latencyMs, List<RetrievedChunk> hits) {
}
