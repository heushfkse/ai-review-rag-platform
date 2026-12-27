package com.aireview.eval;

import com.aireview.config.AppProperties;
import com.aireview.kb.KbInfo;
import com.aireview.kb.retrieve.HybridRetriever;
import com.aireview.kb.retrieve.RetrievalResult;
import com.aireview.kb.retrieve.RetrievedChunk;
import com.aireview.kb.service.KbService;
import com.aireview.review.service.EngineOutcome;
import com.aireview.review.service.ReviewEngine;
import com.aireview.review.service.ReviewIssueDto;
import com.aireview.review.service.ReviewResultDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 内置评测集执行器。
 * mode=retrieval：只跑检索，统计 hitRate@3 与 MRR（快、可复现，不调模型）
 * mode=full：额外调模型，统计 JSON 合法率与 issue 类型召回（慢）
 */
@Service
public class EvalService {

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);
    private static final int TOP_K = 3;
    private static final String DEMO_KB_NAME = "研发规范知识库";

    private final HybridRetriever retriever;
    private final ReviewEngine reviewEngine;
    private final KbService kbService;
    private final ObjectMapper objectMapper;
    private final AppProperties.Review reviewCfg;

    private final List<GoldenCase> cases = new ArrayList<>();

    public EvalService(HybridRetriever retriever, ReviewEngine reviewEngine, KbService kbService,
                       ObjectMapper objectMapper, AppProperties props) {
        this.retriever = retriever;
        this.reviewEngine = reviewEngine;
        this.kbService = kbService;
        this.objectMapper = objectMapper;
        this.reviewCfg = props.getReview();
    }

    @PostConstruct
    public void loadCases() {
        try (InputStream in = new ClassPathResource("eval/golden-set.jsonl").getInputStream()) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                if (line.isBlank()) {
                    continue;
                }
                cases.add(objectMapper.readValue(line, GoldenCase.class));
            }
            log.info("评测集加载完成：{} 条", cases.size());
        } catch (Exception e) {
            log.warn("评测集加载失败: {}", e.getMessage());
        }
    }

    public EvalReport run(String mode, int limit) {
        return run(mode, limit, null);
    }

    public EvalReport run(String mode, int limit, Long kbId) {
        boolean full = "full".equalsIgnoreCase(mode);
        int n = limit > 0 ? Math.min(limit, cases.size()) : cases.size();
        Long targetKb = kbId != null ? kbId : resolveKbId();
        List<EvalCaseResult> details = new ArrayList<>();
        int hits = 0;
        double mrrSum = 0;
        int jsonValid = 0;
        double typeRecallSum = 0;
        List<Long> latencies = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            GoldenCase c = cases.get(i);
            long start = System.currentTimeMillis();
            List<String> docs = new ArrayList<>();
            int firstRank = 0;
            if (targetKb != null && c.getQuery() != null) {
                RetrievalResult retrieval = retriever.retrieve(targetKb, c.getQuery(), TOP_K, "eval-" + c.getId());
                int rank = 1;
                for (RetrievedChunk chunk : retrieval.chunks()) {
                    docs.add(chunk.docName());
                    if (firstRank == 0 && c.getKbDocTitles() != null && c.getKbDocTitles().contains(chunk.docName())) {
                        firstRank = rank;
                    }
                    rank++;
                }
            }
            boolean hit = firstRank > 0;
            if (hit) {
                hits++;
                mrrSum += 1.0 / firstRank;
            }
            boolean caseJsonValid = false;
            double caseRecall = 0;
            if (full && c.getCode() != null && targetKb != null) {
                try {
                    EngineOutcome outcome = reviewEngine.execute("eval-" + c.getId(), c.getCode(),
                            c.getLanguage(), targetKb, reviewCfg.getPromptVersion());
                    caseJsonValid = !outcome.ruleFallback();
                    caseRecall = issueRecall(outcome.result(), c.getExpectedIssueTypes());
                } catch (Exception e) {
                    log.warn("评测用例 {} 调用模型失败: {}", c.getId(), e.getMessage());
                }
                if (caseJsonValid) {
                    jsonValid++;
                }
                typeRecallSum += caseRecall;
            }
            long latency = System.currentTimeMillis() - start;
            latencies.add(latency);
            details.add(new EvalCaseResult(c.getId(), c.getQuery(), hit, firstRank, docs, caseJsonValid, caseRecall, latency));
        }

        double hitRate = n == 0 ? 0 : (double) hits / n;
        double mrr = n == 0 ? 0 : mrrSum / n;
        Double jsonValidRate = full && n > 0 ? (double) jsonValid / n : null;
        Double issueTypeRecall = full && n > 0 ? typeRecallSum / n : null;
        EvalReport report = new EvalReport(full ? "full" : "retrieval", n, round(hitRate), round(mrr),
                jsonValidRate == null ? null : round(jsonValidRate),
                issueTypeRecall == null ? null : round(issueTypeRecall),
                p95(latencies), LocalDateTime.now().toString(), details);
        writeReport(report);
        log.info("评测完成 mode={} cases={} hitRate@3={} mrr={} jsonValidRate={} issueTypeRecall={} p95={}ms",
                report.mode(), report.cases(), report.retrievalHitRate(), report.mrr(),
                report.jsonValidRate(), report.issueTypeRecall(), report.p95LatencyMs());
        return report;
    }

    private double issueRecall(ReviewResultDto result, List<String> expected) {
        if (expected == null || expected.isEmpty()) {
            return 1.0;
        }
        if (result == null || result.getIssues() == null || result.getIssues().isEmpty()) {
            return 0;
        }
        int matched = 0;
        for (String type : expected) {
            String target = type.toUpperCase(Locale.ROOT);
            for (ReviewIssueDto issue : result.getIssues()) {
                String issueType = issue.getType() == null ? "" : issue.getType().toUpperCase(Locale.ROOT);
                String title = issue.getTitle() == null ? "" : issue.getTitle();
                if (issueType.contains(target) || target.contains(issueType) || title.contains(type)) {
                    matched++;
                    break;
                }
            }
        }
        return (double) matched / expected.size();
    }

    /** 优先用 demo 知识库（名称匹配），否则用最新的含文档知识库 */
    private Long resolveKbId() {
        KbInfo demo = kbService.findByName(DEMO_KB_NAME);
        if (demo != null) {
            return demo.getId();
        }
        List<KbInfo> kbs = kbService.list();
        for (KbInfo kb : kbs) {
            if (!kbService.listDocuments(kb.getId()).isEmpty()) {
                return kb.getId();
            }
        }
        return kbs.isEmpty() ? null : kbs.get(0).getId();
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
        return Math.round(v * 10_000d) / 10_000d;
    }

    private void writeReport(EvalReport report) {
        try {
            Path dir = Paths.get("eval", "reports");
            Files.createDirectories(dir);
            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path file = dir.resolve("eval-" + ts + ".json");
            Files.writeString(file, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                    StandardCharsets.UTF_8);
            log.info("评测报告已写入 {}", file.toAbsolutePath());
        } catch (Exception e) {
            log.warn("写评测报告失败: {}", e.getMessage());
        }
    }
}
