package com.aireview.kb.chunk;

/**
 * 清洗后的文档 + 判定出的文档类型，供分块策略选择。
 */
public record CleanedText(String content, boolean code, String extension) {
}
