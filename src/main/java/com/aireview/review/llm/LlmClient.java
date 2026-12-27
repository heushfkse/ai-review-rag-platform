package com.aireview.review.llm;

public interface LlmClient {

    /**
     * @return 模型原始文本（通常是 JSON 或包裹在 ```json 中的 JSON）
     */
    String chat(String model, String systemPrompt, String userPrompt);

    boolean available();
}
