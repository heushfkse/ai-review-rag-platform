package com.aireview.review.service;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 模型输出解析：容忍 ```json 包裹、前后杂文本、裸换行、尾随逗号、被截断的 JSON。
 * 修复后仍无法解析则抛 ReviewParseException（上层重试 → 规则兜底）。
 */
@Component
public class ReviewJsonParser {

    private static final Logger log = LoggerFactory.getLogger(ReviewJsonParser.class);

    private final ObjectMapper mapper = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .enable(JsonReadFeature.ALLOW_UNQUOTED_FIELD_NAMES)
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
            .enable(JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER)
            .build();

    public ReviewResultDto parse(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            throw new ReviewParseException("模型返回为空");
        }
        String json = extractJson(rawText);
        if (json == null) {
            throw new ReviewParseException("未找到 JSON 对象: " + preview(rawText));
        }
        json = repairBareNewlines(json);
        json = closeTruncated(json);
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (Exception e) {
            throw new ReviewParseException("JSON 解析失败: " + e.getMessage() + " | " + preview(json), e);
        }
        if (root == null || !root.isObject()) {
            throw new ReviewParseException("JSON 根节点不是对象: " + preview(json));
        }
        ReviewResultDto result = new ReviewResultDto();
        result.setSummary(text(root, "summary", ""));
        result.setScore(normalizeScore(root.path("score").asInt(70), root.path("issues")));
        List<ReviewIssueDto> issues = new ArrayList<>();
        JsonNode issuesNode = root.path("issues");
        if (issuesNode.isArray()) {
            for (JsonNode item : issuesNode) {
                if (!item.isObject()) {
                    continue;
                }
                ReviewIssueDto issue = new ReviewIssueDto();
                issue.setSeverity(normalizeSeverity(text(item, "severity", "MEDIUM")));
                issue.setType(text(item, "type", text(item, "issueType", "GENERAL")));
                issue.setLine(parseLine(item));
                issue.setTitle(text(item, "title", ""));
                issue.setDetail(text(item, "detail", text(item, "description", "")));
                issue.setSuggestion(text(item, "suggestion", ""));
                issue.setSource("MODEL");
                if (issue.getTitle().isBlank()) {
                    issue.setTitle(issue.getType() + " 问题");
                }
                issues.add(issue);
            }
        }
        result.setIssues(issues);
        if (result.getSummary() == null || result.getSummary().isBlank()) {
            result.setSummary(issues.isEmpty() ? "未发现明显问题" : "发现 " + issues.size() + " 个问题");
        }
        return result;
    }

    private String text(JsonNode node, String field, String fallback) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return fallback;
        }
        String s = v.asText(fallback);
        return s == null ? fallback : s.trim();
    }

    private int parseLine(JsonNode item) {
        for (String field : List.of("line", "lineNumber", "startLine")) {
            JsonNode v = item.path(field);
            if (v.isNumber()) {
                return Math.max(0, v.asInt());
            }
            if (v.isTextual()) {
                String digits = v.asText().replaceAll("[^0-9]", "");
                if (!digits.isEmpty() && digits.length() <= 9) {
                    return Integer.parseInt(digits);
                }
            }
        }
        return 0;
    }

    private String normalizeSeverity(String raw) {
        if (raw == null) {
            return "MEDIUM";
        }
        String v = raw.trim().toUpperCase();
        if (v.startsWith("H") || v.equals("高") || v.equals("严重") || v.equals("CRITICAL") || v.equals("BLOCKER")
                || v.equals("1") || v.equals("2")) {
            return "HIGH";
        }
        if (v.startsWith("M") || v.equals("中") || v.equals("3")) {
            return "MEDIUM";
        }
        if (v.startsWith("L") || v.equals("低") || v.equals("4") || v.equals("5") || v.equals("信息")) {
            return "LOW";
        }
        return "MEDIUM";
    }

    /** 小模型常按 0-10 打分；无高危问题时归一为百分制 */
    private int normalizeScore(int score, JsonNode issues) {
        int s = Math.max(0, Math.min(100, score));
        if (s > 0 && s <= 10) {
            boolean severe = false;
            if (issues.isArray()) {
                for (JsonNode item : issues) {
                    if ("HIGH".equals(normalizeSeverity(text(item, "severity", "MEDIUM")))) {
                        severe = true;
                        break;
                    }
                }
            }
            if (!severe) {
                s = s * 10;
            }
        }
        return s;
    }

    private String extractJson(String text) {
        String t = text.strip();
        int fence = t.indexOf("```");
        if (fence >= 0) {
            int firstNl = t.indexOf('\n', fence);
            int lastFence = t.lastIndexOf("```");
            if (firstNl > 0 && lastFence > firstNl) {
                t = t.substring(firstNl + 1, lastFence).strip();
            }
        }
        int start = t.indexOf('{');
        if (start < 0) {
            return null;
        }
        String from = t.substring(start);
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = 0; i < from.length(); i++) {
            char c = from.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return from.substring(0, i + 1);
                }
            }
        }
        // 没有配对结束符：交给 closeTruncated 补齐
        return from;
    }

    /** 只修「字符串值内部」的裸换行/制表符，避免破坏 pretty-print 结构 */
    private String repairBareNewlines(String json) {
        StringBuilder sb = new StringBuilder(json.length() + 16);
        boolean inString = false;
        boolean escapeNext = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escapeNext) {
                sb.append(c);
                escapeNext = false;
                continue;
            }
            if (c == '\\') {
                sb.append(c);
                if (inString) {
                    escapeNext = true;
                }
                continue;
            }
            if (c == '"') {
                inString = !inString;
                sb.append(c);
                continue;
            }
            if (inString) {
                if (c == '\n') {
                    sb.append("\\n");
                    continue;
                }
                if (c == '\r') {
                    continue;
                }
                if (c == '\t') {
                    sb.append("\\t");
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 补齐被 num_predict 截断的 JSON：合上未闭合字符串与括号栈 */
    private String closeTruncated(String json) {
        StringBuilder sb = new StringBuilder(json);
        boolean inString = false;
        boolean escape = false;
        java.util.ArrayDeque<Character> stack = new java.util.ArrayDeque<>();
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                stack.push('}');
            } else if (c == '[') {
                stack.push(']');
            } else if ((c == '}' || c == ']') && !stack.isEmpty() && stack.peek() == c) {
                stack.pop();
            }
        }
        if (inString) {
            sb.append('"');
        }
        while (!stack.isEmpty()) {
            sb.append(stack.pop());
        }
        return sb.toString();
    }

    private String preview(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ");
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }
}
