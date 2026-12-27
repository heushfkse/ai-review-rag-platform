package com.aireview.observability;

import com.aireview.common.ApiResponse;
import com.aireview.kb.retrieve.RetrievalLog;
import com.aireview.kb.retrieve.RetrievalLogMapper;
import com.aireview.review.ReviewState;
import com.aireview.review.ReviewTask;
import com.aireview.review.ReviewTaskMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Tag(name = "可观测")
@RestController
@RequestMapping("/api/metrics")
public class MetricsController {

    private final ReviewTaskMapper taskMapper;
    private final RetrievalLogMapper retrievalLogMapper;
    private final MetricsRecorder metrics;

    public MetricsController(ReviewTaskMapper taskMapper, RetrievalLogMapper retrievalLogMapper,
                             MetricsRecorder metrics) {
        this.taskMapper = taskMapper;
        this.retrievalLogMapper = retrievalLogMapper;
        this.metrics = metrics;
    }

    @Operation(summary = "运行指标汇总")
    @GetMapping("/summary")
    public ApiResponse<Map<String, Object>> summary() {
        Map<String, Object> data = new LinkedHashMap<>();

        Map<String, Long> distribution = new LinkedHashMap<>();
        for (ReviewState state : ReviewState.values()) {
            distribution.put(state.name(), 0L);
        }
        List<Map<String, Object>> rows = taskMapper.selectMaps(new QueryWrapper<ReviewTask>()
                .select("state", "count(*) as cnt").groupBy("state"));
        long total = 0;
        for (Map<String, Object> row : rows) {
            String state = String.valueOf(row.get("state"));
            long cnt = ((Number) row.get("cnt")).longValue();
            distribution.put(state, cnt);
            total += cnt;
        }
        data.put("taskStateDistribution", distribution);
        data.put("totalTasks", total);

        long cachedCount = taskMapper.selectCount(Wrappers.<ReviewTask>lambdaQuery().eq(ReviewTask::getCached, 1));
        data.put("cacheHitCount", cachedCount);
        data.put("cacheHitRate", total == 0 ? 0d : round((double) cachedCount / total));
        data.put("processCacheHit", (long) metrics.cacheHitCount());
        data.put("processCacheMiss", (long) metrics.cacheMissCount());

        long degradedTasks = taskMapper.selectCount(Wrappers.<ReviewTask>lambdaQuery()
                .like(ReviewTask::getResultJson, "\"degraded\":true"));
        data.put("degradedCount", metrics.degradedTotal());
        data.put("degradedTasksInDb", degradedTasks);
        data.put("ruleFallbackCount", metrics.ruleFallbackCount());
        data.put("embeddingFallbackCount", metrics.embeddingFallbackTotal());
        data.put("dimensionSkipped", metrics.dimensionSkippedTotal());
        data.put("llmCallCount", metrics.llmCallCount());

        List<Long> latencies = taskMapper.selectList(Wrappers.<ReviewTask>lambdaQuery()
                        .eq(ReviewTask::getState, ReviewState.SUCCESS.name())
                        .select(ReviewTask::getLatencyMs)
                        .orderByDesc(ReviewTask::getId)
                        .last("limit 500"))
                .stream().map(t -> t.getLatencyMs() == null ? 0L : t.getLatencyMs()).toList();
        data.put("avgLatencyMs", latencies.isEmpty() ? 0d : round(latencies.stream().mapToLong(Long::longValue).average().orElse(0)));
        data.put("p95LatencyMs", p95(latencies));

        List<Long> retrievalLatencies = retrievalLogMapper.selectList(Wrappers.<RetrievalLog>lambdaQuery()
                        .select(RetrievalLog::getLatencyMs)
                        .orderByDesc(RetrievalLog::getId)
                        .last("limit 500"))
                .stream().map(r -> r.getLatencyMs() == null ? 0L : r.getLatencyMs()).toList();
        data.put("retrievalCount", retrievalLogMapper.selectCount(null));
        data.put("avgRetrievalMs", retrievalLatencies.isEmpty() ? 0d
                : round(retrievalLatencies.stream().mapToLong(Long::longValue).average().orElse(0)));
        data.put("retrievalDegradedCount", retrievalLogMapper.selectCount(
                Wrappers.<RetrievalLog>lambdaQuery().eq(RetrievalLog::getDegraded, 1)));
        return ApiResponse.ok(data);
    }

    private long p95(List<Long> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int idx = (int) Math.ceil(sorted.size() * 0.95) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }

    private double round(double v) {
        return Math.round(v * 100d) / 100d;
    }
}
