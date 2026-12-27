package com.aireview.review.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewJsonParserTest {

    private final ReviewJsonParser parser = new ReviewJsonParser();

    @Test
    @DisplayName("解析被 ```json 包裹的输出")
    void parseFencedJson() {
        String raw = """
                下面是审查结果：
                ```json
                {"summary":"存在 SQL 注入风险","score":40,"issues":[
                  {"severity":"HIGH","type":"SQL_INJECTION","line":12,"title":"SQL 拼接","detail":"用户输入拼进 SQL","suggestion":"用 PreparedStatement"}
                ]}
                ```
                希望有帮助。
                """;
        ReviewResultDto result = parser.parse(raw);

        assertEquals(40, result.getScore());
        assertEquals(1, result.getIssues().size());
        ReviewIssueDto issue = result.getIssues().get(0);
        assertEquals("HIGH", issue.getSeverity());
        assertEquals("SQL_INJECTION", issue.getType());
        assertEquals(12, issue.getLine());
        assertEquals("MODEL", issue.getSource());
    }

    @Test
    @DisplayName("前后有杂文本也能提取 JSON，并兼容中文 severity 与 0-10 分制")
    void parseWithNoiseAndNormalize() {
        String raw = "审查如下 blah blah {\"summary\":\"命名不规范\",\"score\":8,\"issues\":"
                + "[{\"severity\":\"中\",\"type\":\"NAMING\",\"title\":\"变量命名\",\"detail\":\"用了大写开头\",\"suggestion\":\"改小驼峰\"}]} 以上。";
        ReviewResultDto result = parser.parse(raw);

        assertEquals(80, result.getScore(), "0-10 分制且无高危问题应归一为百分制");
        assertEquals("MEDIUM", result.getIssues().get(0).getSeverity());
    }

    @Test
    @DisplayName("带裸换行的字符串能被修复")
    void parseBareNewlineInString() {
        String raw = "{\"summary\":\"有问题\n需要修复\",\"score\":70,\"issues\":[]}";
        ReviewResultDto result = parser.parse(raw);
        assertTrue(result.getSummary().contains("有问题"));
        assertTrue(result.getIssues().isEmpty());
    }

    @Test
    @DisplayName("非法 JSON 修复失败后抛 ReviewParseException")
    void invalidJsonThrows() {
        assertThrows(ReviewParseException.class, () -> parser.parse("完全不是 json 的一段话"));
        assertThrows(ReviewParseException.class, () -> parser.parse(""));
        assertThrows(ReviewParseException.class, () -> parser.parse(null));
    }

    @Test
    @DisplayName("空 issues 时给默认 summary")
    void emptyIssues() {
        ReviewResultDto result = parser.parse("{\"score\":100,\"issues\":[]}");
        assertFalse(result.getSummary().isBlank());
        assertEquals(100, result.getScore());
    }
}
