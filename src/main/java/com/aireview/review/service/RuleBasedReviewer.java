package com.aireview.review.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 规则兜底审查：模型不可用 / 输出无法解析时使用，保证任务仍能给出可解释的结论。
 * 结果 source=RULE，覆盖最常见的 6 类问题。
 */
@Component
public class RuleBasedReviewer {

    private static final Pattern SECRET = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key)\\s*=\\s*\"[^\"]{4,}\"");
    private static final Pattern SQL_CONCAT = Pattern.compile(
            "(?i)\"[^\"]*(select\\s|insert\\s+into|update\\s|delete\\s+from|where\\s)[^\"]*\"\\s*\\+|" +
                    "\\+\\s*\"[^\"]*(where\\s|values\\s*\\()", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRING_EQ = Pattern.compile("(==|!=)\\s*\"[^\"]*\"|\"[^\"]*\"\\s*(==|!=)");
    private static final Pattern DEBUG_OUT = Pattern.compile("System\\.(out|err)\\.print|printStackTrace\\s*\\(");
    private static final Pattern TODO = Pattern.compile("(?i)//\\s*(TODO|FIXME|XXX)|/\\*\\s*(TODO|FIXME)");
    private static final Pattern CATCH = Pattern.compile("catch\\s*\\([^)]*\\)\\s*\\{");

    public List<ReviewIssueDto> review(String code) {
        List<ReviewIssueDto> issues = new ArrayList<>();
        if (code == null || code.isBlank()) {
            return issues;
        }
        String[] lines = code.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int lineNo = i + 1;
            if (TODO.matcher(line).find()) {
                issues.add(issue("LOW", "TODO_LEFT", lineNo, "遗留 TODO/FIXME",
                        "代码中存在未完成的待办标记", "实现后删除标记，或转为正式需求跟踪"));
            }
            if (CATCH.matcher(line).find() && emptyCatch(lines, i)) {
                issues.add(issue("HIGH", "EMPTY_CATCH", lineNo, "空 catch 吞掉异常",
                        "捕获异常后没有任何处理，故障无法定位", "至少记录日志，或包装为业务异常抛出"));
            }
            if (DEBUG_OUT.matcher(line).find()) {
                issues.add(issue("LOW", "DEBUG_OUTPUT", lineNo, "调试输出",
                        "生产代码使用 System.out/printStackTrace 输出", "改用 SLF4J 日志并区分级别"));
            }
            Matcher secret = SECRET.matcher(line);
            if (secret.find()) {
                issues.add(issue("HIGH", "HARDCODED_SECRET", lineNo, "硬编码敏感信息",
                        "口令/密钥写死在源码中，泄漏后无法快速轮换", "改为配置中心或环境变量注入"));
            }
            if (SQL_CONCAT.matcher(line).find()) {
                issues.add(issue("HIGH", "SQL_INJECTION", lineNo, "SQL 字符串拼接",
                        "SQL 由字符串拼接生成，存在注入风险", "使用 PreparedStatement 参数化查询"));
            }
            if (STRING_EQ.matcher(line).find()) {
                issues.add(issue("MEDIUM", "STRING_EQUAL", lineNo, "字符串用 == 比较",
                        "== 比较的是引用，字符串内容比较应使用 equals", "改为 equals / Objects.equals"));
            }
        }
        return limit(issues, 8);
    }

    public ReviewResultDto fallback(String code, String reason, int maskedCount) {
        List<ReviewIssueDto> issues = review(code);
        ReviewResultDto result = new ReviewResultDto();
        result.setIssues(issues);
        result.setScore(score(issues));
        result.setSummary(issues.isEmpty()
                ? "模型不可用，规则兜底未发现明显问题（" + reason + "）"
                : "模型不可用，已用规则兜底检出 " + issues.size() + " 个问题（" + reason + "）");
        result.setDegraded(true);
        result.setDegradedReason(reason);
        result.setMaskedCount(maskedCount);
        return result;
    }

    public int score(List<ReviewIssueDto> issues) {
        int score = 100;
        for (ReviewIssueDto issue : issues) {
            switch (issue.getSeverity()) {
                case "HIGH" -> score -= 18;
                case "MEDIUM" -> score -= 7;
                default -> score -= 2;
            }
        }
        return Math.max(20, Math.min(100, score));
    }

    private boolean emptyCatch(String[] lines, int index) {
        String rest = lines[index].substring(lines[index].indexOf('{') + 1).trim();
        if (rest.startsWith("}")) {
            return true;
        }
        if (!rest.isEmpty()) {
            return false;
        }
        for (int k = index + 1; k < Math.min(lines.length, index + 3); k++) {
            String next = lines[k].trim();
            if (next.isEmpty() || next.startsWith("//")) {
                continue;
            }
            return next.startsWith("}");
        }
        return false;
    }

    private ReviewIssueDto issue(String severity, String type, int line, String title, String detail, String suggestion) {
        ReviewIssueDto dto = new ReviewIssueDto();
        dto.setSeverity(severity);
        dto.setType(type);
        dto.setLine(line);
        dto.setTitle(title);
        dto.setDetail(detail);
        dto.setSuggestion(suggestion);
        dto.setSource("RULE");
        return dto;
    }

    private List<ReviewIssueDto> limit(List<ReviewIssueDto> issues, int max) {
        return issues.size() <= max ? issues : new ArrayList<>(issues.subList(0, max));
    }
}
