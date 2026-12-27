package com.aireview.review.service;

import com.aireview.config.AppProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 提示词版本管理：classpath:prompts/review-v{1,2}.md。
 * v1 基础审查；v2 追加团队规范片段（{{EVIDENCE}}）、引用要求、few-shot 与严格 JSON schema。
 */
@Component
public class ReviewPromptBuilder {

    private static final Logger log = LoggerFactory.getLogger(ReviewPromptBuilder.class);
    private static final String DEFAULT_VERSION = "v2";

    private final AppProperties.Review cfg;
    private final Map<String, String> templates = new LinkedHashMap<>();

    public ReviewPromptBuilder(AppProperties props) {
        this.cfg = props.getReview();
    }

    @PostConstruct
    public void load() {
        templates.put("v1", read("prompts/review-v1.md"));
        templates.put("v2", read("prompts/review-v2.md"));
        log.info("已加载 Prompt 版本: {}", templates.keySet());
    }

    public boolean supports(String version) {
        return version != null && templates.containsKey(version);
    }

    public Prompt build(String version, String language, String maskedCode, String evidence, boolean degraded) {
        String ver = supports(version) ? version : DEFAULT_VERSION;
        String lang = language == null || language.isBlank() ? "java" : language.trim().toLowerCase();
        String evidenceText = evidence == null || evidence.isBlank()
                ? "（未检索到团队规范片段）"
                : evidence;
        String system = templates.get(ver)
                .replace("{{LANGUAGE}}", lang)
                .replace("{{EVIDENCE}}", evidenceText);

        StringBuilder user = new StringBuilder();
        user.append("请审查以下 ").append(lang).append(" 代码（行号从 1 开始计数）：\n\n");
        user.append("```").append(lang).append('\n').append(clip(maskedCode)).append("\n```\n");
        if (degraded) {
            user.append("\n注意：本次未检索到团队规范，请按通用最佳实践审查，并在 summary 中注明。");
        }
        user.append("\n只输出 JSON 对象。");
        return new Prompt(ver, system, user.toString());
    }

    /** 重试时在 user 末尾追加更强约束 */
    public Prompt strictJson(Prompt origin) {
        return new Prompt(origin.version(), origin.system(),
                origin.user() + "\n\n上一次输出无法被解析。请严格只输出一个 JSON 对象："
                        + "不要 markdown、不要解释、不要注释、字符串内不要出现裸换行。");
    }

    private String clip(String code) {
        if (code == null) {
            return "";
        }
        int max = cfg.getMaxCodeChars();
        if (code.length() <= max) {
            return code;
        }
        return code.substring(0, max) + "\n// ... 代码过长已截断 ...";
    }

    private String read(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("加载 Prompt 模板失败: " + path, e);
        }
    }

    public record Prompt(String version, String system, String user) {
    }
}
