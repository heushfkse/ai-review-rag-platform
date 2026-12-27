package com.aireview.kb.chunk;

import com.aireview.common.BizException;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 文本清洗：BOM / 换行风格 / 行尾空格 / 连续空行 归一化，并识别文档类型。
 */
@Component
public class TextCleaner {

    private static final Set<String> CODE_EXT = new HashSet<>(Arrays.asList(
            "java", "js", "ts", "jsx", "tsx", "py", "go", "kt", "cs", "php", "rb", "scala", "rs", "c", "cpp", "h", "sql"));

    private static final Set<String> SUPPORTED_EXT = new HashSet<>(Arrays.asList(
            "md", "markdown", "txt", "text", "java", "js", "ts", "jsx", "tsx", "py", "go",
            "kt", "sql", "xml", "yml", "yaml", "json", "properties", "sh", "cs", "php", "rb"));

    public CleanedText clean(String raw, String fileName) {
        if (raw == null || raw.isBlank()) {
            throw BizException.badRequest("文档内容为空");
        }
        String text = raw;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        text = text.replace("\u0000", "");
        text = text.replace("\t", "    ");

        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        int blankRun = 0;
        for (String line : lines) {
            String trimmedRight = stripTrailing(line);
            if (trimmedRight.isEmpty()) {
                blankRun++;
                if (blankRun > 1) {
                    continue;
                }
            } else {
                blankRun = 0;
            }
            sb.append(trimmedRight).append('\n');
        }
        String cleaned = sb.toString().trim();
        if (cleaned.isEmpty()) {
            throw BizException.badRequest("文档清洗后内容为空");
        }
        String ext = extension(fileName);
        boolean code = CODE_EXT.contains(ext);
        return new CleanedText(cleaned, code, ext);
    }

    private static String stripTrailing(String line) {
        int end = line.length();
        while (end > 0 && (line.charAt(end - 1) == ' ' || line.charAt(end - 1) == '\u00a0')) {
            end--;
        }
        return line.substring(0, end);
    }

    public static String extension(String fileName) {
        if (fileName == null) {
            return "txt";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "txt";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean supported(String fileName) {
        return SUPPORTED_EXT.contains(extension(fileName));
    }
}
