package com.aireview.kb.chunk;

import com.aireview.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkerTest {

    private CodeAwareChunker chunker;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getChunk().setTargetSize(200);
        props.getChunk().setOverlap(50);
        props.getChunk().setMaxSize(400);
        props.getChunk().setMinSize(30);
        props.getChunk().setKeywordTopN(10);
        chunker = new CodeAwareChunker(props);
    }

    @Test
    @DisplayName("Markdown 按标题层级切分并生成 headingPath")
    void markdownHeadings() {
        String md = """
                # Java 规范

                命名规范总述，变量使用小驼峰命名，禁止拼音缩写。

                ## 命名

                ### 变量

                变量必须使用小驼峰，布尔变量以 is 开头，常量全大写下划线分割。

                ### 方法

                方法名使用动词开头的小驼峰，例如 queryUserById 与 buildPrompt。
                """;
        List<ChunkData> chunks = chunker.chunk(new CleanedText(md, false, "md"), "规范.md");

        assertFalse(chunks.isEmpty(), "应至少切出一个 chunk");
        assertTrue(chunks.stream().anyMatch(c -> c.headingPath().contains("Java 规范 > 命名 > 变量")),
                "应存在 'Java 规范 > 命名 > 变量' 的标题路径，实际=" + chunks.stream().map(ChunkData::headingPath).toList());
        assertTrue(chunks.stream().anyMatch(c -> c.headingPath().contains("Java 规范 > 命名 > 方法")));
        assertTrue(chunks.stream().allMatch(c -> c.content().length() >= 30), "小于 30 字符的块应被丢弃");
        assertFalse(chunks.get(0).keywords().isBlank(), "应预计算关键词");
    }

    @Test
    @DisplayName("代码文档按 class / 方法边界切分")
    void codeByMethodBoundary() {
        String code = """
                package com.demo;

                import java.util.List;

                public class OrderService {

                    private int count = 0;

                    public List<String> queryOrder(String userId) {
                        String sql = "select * from tb_order where user_id=?";
                        return jdbcTemplate.queryForList(sql, userId);
                    }

                    private void saveTotal(double total) {
                        this.count++;
                        System.out.println("saved " + total + " with count " + this.count);
                    }
                }
                """;
        List<ChunkData> chunks = chunker.chunk(new CleanedText(code, true, "java"), "OrderService.java");

        List<String> paths = chunks.stream().map(ChunkData::headingPath).toList();
        assertTrue(paths.contains("OrderService > queryOrder"), "应有方法级 chunk，实际=" + paths);
        assertTrue(paths.contains("OrderService > saveTotal"), "应有方法级 chunk，实际=" + paths);
        // 两个方法必须落在不同 chunk 里
        long methodChunks = chunks.stream().filter(c -> c.content().contains("queryOrder")).count();
        assertEquals(1, methodChunks);
    }

    @Test
    @DisplayName("超长文本按段落 + 重叠滑窗切分，块长度受控且有重叠")
    void longTextOverlapSliding() {
        StringBuilder sb = new StringBuilder("# 长文档\n\n");
        for (int i = 0; i < 12; i++) {
            sb.append("第").append(i).append("段：金额必须使用 BigDecimal 计算，禁止使用 double。")
                    .append("同时禁止在循环内查询数据库，必须批量查询后再组装结果。\n\n");
        }
        String content = sb.toString();
        List<ChunkData> chunks = chunker.chunk(new CleanedText(content, false, "md"), "long.md");

        assertTrue(chunks.size() >= 3, "超长文档应切成多块，实际=" + chunks.size());
        for (ChunkData chunk : chunks) {
            assertTrue(chunk.content().length() <= 200 + 50 + 5,
                    "单块长度不应超过 target+overlap，实际=" + chunk.content().length());
        }
        String first = chunks.get(0).content();
        String second = chunks.get(1).content();
        String tail = first.substring(Math.max(0, first.length() - 60));
        boolean overlapped = false;
        for (String line : tail.split("\n")) {
            if (line.length() >= 10 && second.contains(line.trim())) {
                overlapped = true;
                break;
            }
        }
        assertTrue(overlapped, "相邻块之间应有重叠内容");
    }

    @Test
    @DisplayName("TextCleaner 归一化 BOM / 换行 / 行尾空格 / 连续空行")
    void cleanerNormalizes() {
        TextCleaner cleaner = new TextCleaner();
        String raw = "\uFEFF# 标题  \r\n\r\n\r\n\r\n正文内容，变量命名使用小驼峰。  \r\n";
        CleanedText cleaned = cleaner.clean(raw, "a.md");

        assertFalse(cleaned.content().startsWith("\uFEFF"));
        assertFalse(cleaned.content().contains("\r"));
        assertFalse(cleaned.content().contains("\n\n\n"), "连续空行应压缩");
        assertFalse(cleaned.content().contains("  \n"), "行尾空格应清理");
        assertEquals("md", cleaned.extension());
        assertFalse(cleaned.code());
    }
}
