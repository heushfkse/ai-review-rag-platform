package com.aireview.review.worker;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待执行任务的代码原文暂存（任务表不落代码，避免大文本入库）。
 * 进程重启后尚未执行的任务会在补偿任务里被判为 FAILED(REQUEUE_TIMEOUT)。
 */
@Component
public class ReviewCodeRegistry {

    private final Map<String, String> codes = new ConcurrentHashMap<>();

    public void put(String taskId, String code) {
        codes.put(taskId, code);
    }

    public String get(String taskId) {
        return codes.get(taskId);
    }

    public void remove(String taskId) {
        codes.remove(taskId);
    }

    public int size() {
        return codes.size();
    }
}
