package com.aireview;

import com.aireview.kb.KbChunk;
import com.aireview.kb.KbChunkMapper;
import com.aireview.kb.KbDocument;
import com.aireview.kb.KbDocumentMapper;
import com.aireview.kb.KbInfo;
import com.aireview.kb.KbInfoMapper;
import com.aireview.kb.retrieve.RetrievalLog;
import com.aireview.kb.retrieve.RetrievalLogMapper;
import com.aireview.review.ReviewCitation;
import com.aireview.review.ReviewCitationMapper;
import com.aireview.review.ReviewTask;
import com.aireview.review.ReviewTaskMapper;
import com.aireview.review.llm.LlmClient;
import com.aireview.review.service.ReviewDetailResult;
import com.aireview.review.service.ReviewService;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * 集成测试基类：真实 MySQL(aireview_test) + Redis(DB1)，模型换成本地 stub，避免慢调用。
 * 每个用例前清表 + 清 Redis，保证可重复执行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(BaseIT.StubLlmConfig.class)
public abstract class BaseIT {

    public static final String STUB_RESULT_JSON = """
            {"summary":"存在 SQL 注入风险","score":40,"issues":[{"severity":"HIGH","type":"SQL_INJECTION",\
            "line":11,"title":"SQL 字符串拼接","detail":"用户输入直接拼进 SQL","suggestion":"改用 PreparedStatement"}]}""";

    @Autowired
    protected ReviewService reviewService;
    @Autowired
    protected ReviewTaskMapper taskMapper;
    @Autowired
    protected ReviewCitationMapper citationMapper;
    @Autowired
    protected KbInfoMapper kbInfoMapper;
    @Autowired
    protected KbDocumentMapper kbDocumentMapper;
    @Autowired
    protected KbChunkMapper kbChunkMapper;
    @Autowired
    protected RetrievalLogMapper retrievalLogMapper;
    @Autowired
    protected StringRedisTemplate redisTemplate;
    @Autowired
    protected TestRestTemplate restTemplate;

    @BeforeEach
    void cleanState() {
        kbChunkMapper.delete(Wrappers.<KbChunk>emptyWrapper());
        kbDocumentMapper.delete(Wrappers.<KbDocument>emptyWrapper());
        kbInfoMapper.delete(Wrappers.<KbInfo>emptyWrapper());
        citationMapper.delete(Wrappers.<ReviewCitation>emptyWrapper());
        taskMapper.delete(Wrappers.<ReviewTask>emptyWrapper());
        retrievalLogMapper.delete(Wrappers.<RetrievalLog>emptyWrapper());
        redisTemplate.execute((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        StubLlmConfig.CALLS.set(0);
    }

    protected ReviewDetailResult awaitTerminal(String taskId, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            ReviewDetailResult detail = reviewService.detail(taskId);
            if (!"PENDING".equals(detail.state()) && !"RUNNING".equals(detail.state())) {
                return detail;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail("任务在 " + timeoutMs + "ms 内未结束: " + taskId);
        return null;
    }

    @TestConfiguration
    public static class StubLlmConfig {

        public static final AtomicInteger CALLS = new AtomicInteger();

        @Bean
        @Primary
        public LlmClient stubLlmClient() {
            return new LlmClient() {
                @Override
                public String chat(String model, String systemPrompt, String userPrompt) {
                    CALLS.incrementAndGet();
                    return STUB_RESULT_JSON;
                }

                @Override
                public boolean available() {
                    return true;
                }
            };
        }
    }
}
