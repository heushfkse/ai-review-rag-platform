package com.aireview.kb.chunk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量分词/关键词提取：只服务于关键词召回与关键词打分，不追求语言学精度。
 * 英文按标识符切分（含驼峰拆分），中文按 CJK 连续串 + 二元滑窗。
 */
public final class Tokenizer {

    private static final Pattern LATIN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{1,40}");
    private static final Pattern CJK_RUN = Pattern.compile("[\\u4e00-\\u9fa5]{2,20}");

    private static final Set<String> STOPWORDS = new HashSet<>(Arrays.asList(
            "the", "and", "for", "with", "this", "that", "from", "are", "was", "not",
            "return", "public", "private", "protected", "class", "static", "void", "final",
            "int", "long", "new", "else", "true", "false", "null", "string", "import", "package",
            "var", "let", "const", "function", "def", "self", "throws", "throw", "try", "catch",
            "即", "的", "了", "是", "在", "和", "与", "或", "也", "都", "被", "把", "对"));

    private Tokenizer() {
    }

    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        Matcher m = LATIN.matcher(text);
        while (m.find()) {
            String raw = m.group();
            String lower = raw.toLowerCase(Locale.ROOT);
            if (lower.length() >= 2 && !STOPWORDS.contains(lower)) {
                out.add(lower);
            }
            // 驼峰拆分：getUserName -> user name
            for (String part : splitCamel(raw)) {
                String p = part.toLowerCase(Locale.ROOT);
                if (p.length() >= 3 && !STOPWORDS.contains(p) && !p.equals(lower)) {
                    out.add(p);
                }
            }
        }
        Matcher c = CJK_RUN.matcher(text);
        while (c.find()) {
            String run = c.group();
            if (run.length() <= 8) {
                out.add(run);
            }
            for (int i = 0; i + 2 <= run.length(); i++) {
                out.add(run.substring(i, i + 2));
            }
        }
        return out;
    }

    private static List<String> splitCamel(String s) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '_' || ch == '-' || ch == '$') {
                if (cur.length() > 0) {
                    parts.add(cur.toString());
                    cur.setLength(0);
                }
                continue;
            }
            if (Character.isUpperCase(ch) && cur.length() > 0) {
                parts.add(cur.toString());
                cur.setLength(0);
            }
            cur.append(ch);
        }
        if (cur.length() > 0) {
            parts.add(cur.toString());
        }
        return parts;
    }

    /** 词频统计，按出现次数降序（同频按字典序，保证确定性） */
    public static Map<String, Integer> termFrequency(String text) {
        Map<String, Integer> freq = new LinkedHashMap<>();
        for (String t : tokens(text)) {
            freq.merge(t, 1, Integer::sum);
        }
        return freq;
    }

    /** 逗号分隔的 topN 关键词 */
    public static String keywords(String text, int topN) {
        Map<String, Integer> freq = termFrequency(text);
        return freq.entrySet().stream()
                .filter(e -> e.getValue() >= 1)
                .sorted((a, b) -> {
                    int c = Integer.compare(b.getValue(), a.getValue());
                    if (c != 0) {
                        return c;
                    }
                    return a.getKey().compareTo(b.getKey());
                })
                .limit(Math.max(1, topN))
                .map(Map.Entry::getKey)
                .reduce((a, b) -> a + "," + b)
                .orElse("");
    }

    public static Set<String> tokenSet(String text) {
        return new HashSet<>(tokens(text));
    }
}
