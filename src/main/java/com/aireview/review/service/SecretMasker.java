package com.aireview.review.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感信息脱敏：调用模型前把口令/密钥/token/私钥/手机号/身份证替换为 ***，
 * 避免敏感数据被发给本地或远端模型，也避免落进日志与结果 JSON。
 */
public final class SecretMasker {

    private static final Pattern SECRET_ASSIGN = Pattern.compile(
            "(?i)((?:api[_-]?key|secret|secret[_-]?key|token|access[_-]?key|private[_-]?key|password|passwd|pwd)\\s*[:=]\\s*)" +
                    "(\"[^\"]{3,}\"|'[^']{3,}'|[^\\s,;)]{4,})");

    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----");

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern URL_CREDENTIALS = Pattern.compile(
            "([a-zA-Z][a-zA-Z0-9+.-]*://[^:/\\s]+):([^@\\s/]+)@");

    private SecretMasker() {
    }

    public static MaskResult mask(String text) {
        if (text == null || text.isEmpty()) {
            return new MaskResult("", 0);
        }
        int[] count = {0};
        String out = PRIVATE_KEY.matcher(text).replaceAll(m -> {
            count[0]++;
            return "***";
        });
        out = SECRET_ASSIGN.matcher(out).replaceAll(m -> {
            count[0]++;
            return Matcher.quoteReplacement(m.group(1) + "***");
        });
        out = URL_CREDENTIALS.matcher(out).replaceAll(m -> {
            count[0]++;
            return Matcher.quoteReplacement(m.group(1) + ":***@");
        });
        out = PHONE.matcher(out).replaceAll(m -> {
            count[0]++;
            return "***";
        });
        out = ID_CARD.matcher(out).replaceAll(m -> {
            count[0]++;
            return "***";
        });
        return new MaskResult(out, count[0]);
    }

    public record MaskResult(String text, int maskedCount) {
    }
}
