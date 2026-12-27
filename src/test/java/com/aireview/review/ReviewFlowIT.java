package com.aireview.review;

import com.aireview.BaseIT;
import com.aireview.kb.KbInfo;
import com.aireview.kb.controller.CreateKbRequest;
import com.aireview.kb.controller.IngestResult;
import com.aireview.kb.service.KbService;
import com.aireview.review.controller.ReviewSubmitRequest;
import com.aireview.review.service.ReviewDetailResult;
import com.aireview.review.service.SubmitResult;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewFlowIT extends BaseIT {

    private static final String SPEC = """
            # SQL 访问规范

            ## 注入防护

            所有查询必须使用 PreparedStatement 参数绑定，禁止字符串拼接 sql。
            select 语句中禁止把用户输入直接拼进去，禁止在 where 条件里拼 name 参数。

            ## 日志规范

            生产代码禁止 System.out.println 与 printStackTrace，必须使用 SLF4J。
            口令 password 禁止打印到日志。
            """;

    private static final String CODE = """
            public class UserDao {
                public String query(String name) {
                    String password = "Root@123456";
                    String sql = "select * from t_user where name='" + name + "'";
                    System.out.println(sql + password);
                    return sql;
                }
            }
            """;

    @Autowired
    private KbService kbService;

    private Long createKbWithDoc() {
        KbInfo kb = kbService.create(new CreateKbRequest("IT 知识库", "集成测试"));
        IngestResult ingest = kbService.ingest(kb.getId(), "sql-spec.md", SPEC);
        assertTrue(ingest.chunkCount() > 0, "规范文档应切出 chunk");
        return kb.getId();
    }

    @Test
    @DisplayName("PENDING -> SUCCESS，issues 与 citations 落库")
    void pendingToSuccessWithIssuesAndCitations() {
        Long kbId = createKbWithDoc();

        SubmitResult submit = reviewService.submit(new ReviewSubmitRequest(CODE, "java", kbId, "v2"), "flow-key-3001");
        assertEquals("PENDING", submit.state());

        ReviewDetailResult detail = awaitTerminal(submit.taskId(), 15_000);
        assertEquals("SUCCESS", detail.state());
        assertEquals(1, detail.issueCount());
        assertNotNull(detail.result());
        assertEquals("HIGH", detail.result().getIssues().get(0).getSeverity());
        assertEquals("SQL_INJECTION", detail.result().getIssues().get(0).getType());
        assertEquals(1, detail.result().getMaskedCount(), "硬编码口令应被脱敏 1 处");
        assertFalse(detail.result().getCitations().isEmpty(), "应带检索引用");
        assertTrue(citationMapper.selectCount(Wrappers.<ReviewCitation>lambdaQuery()
                .eq(ReviewCitation::getTaskId, submit.taskId())) >= 1, "引用应落库");
        assertTrue(taskMapper.selectCount(Wrappers.<ReviewTask>lambdaQuery()
                .eq(ReviewTask::getTaskId, submit.taskId())
                .eq(ReviewTask::getState, ReviewState.SUCCESS.name())) == 1);
    }

    @Test
    @DisplayName("SSE 先推 state 再推 result")
    void sseStreamPushesStateAndResult() {
        Long kbId = createKbWithDoc();
        SubmitResult submit = reviewService.submit(new ReviewSubmitRequest(CODE, "java", kbId, "v2"), "flow-key-3002");

        String body = restTemplate.getForObject("/api/reviews/" + submit.taskId() + "/stream", String.class);

        assertNotNull(body);
        assertTrue(body.contains("event:state"), "SSE 应先推送 state 事件，实际=" + body);
        assertTrue(body.contains("event:result"), "SSE 最终应推送 result 事件，实际=" + body);
        assertTrue(body.contains("SUCCESS"));
        assertTrue(body.contains("SQL_INJECTION"));
    }

    @Test
    @DisplayName("任务列表与指标接口可用")
    void listAndMetrics() {
        Long kbId = createKbWithDoc();
        SubmitResult submit = reviewService.submit(new ReviewSubmitRequest(CODE, "java", kbId, "v2"), "flow-key-3003");
        awaitTerminal(submit.taskId(), 15_000);

        String list = restTemplate.getForObject("/api/reviews?state=SUCCESS&page=1&size=5", String.class);
        assertNotNull(list);
        assertTrue(list.contains(submit.taskId()));

        String summary = restTemplate.getForObject("/api/metrics/summary", String.class);
        assertNotNull(summary);
        assertTrue(summary.contains("taskStateDistribution"));
        assertTrue(summary.contains("avgLatencyMs"));
    }
}
