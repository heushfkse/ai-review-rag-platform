package com.aireview.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration
public class ExecutorConfig {

    public static final String REVIEW_EXECUTOR = "reviewExecutor";
    public static final String STREAM_EXECUTOR = "streamExecutor";
    public static final String LLM_EXECUTOR = "llmExecutor";

    /**
     * 审查线程池：core=4, max=8, queue=32；队列满立即抛 RejectedExecutionException，
     * 由提交方把任务置为 FAILED(BUSY)，避免无限堆积。
     */
    @Bean(name = REVIEW_EXECUTOR)
    public ThreadPoolTaskExecutor reviewExecutor(AppProperties props) {
        AppProperties.Review review = props.getReview();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(review.getPoolCore());
        executor.setMaxPoolSize(review.getPoolMax());
        executor.setQueueCapacity(review.getPoolQueue());
        executor.setThreadNamePrefix("review-worker-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    /** SSE / 补偿任务用的轻量线程池 */
    @Bean(name = STREAM_EXECUTOR)
    public ThreadPoolTaskExecutor streamExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("review-stream-");
        executor.initialize();
        return executor;
    }

    /**
     * 模型调用专用线程池：worker 在里面提交 Callable 后用 Future.get(timeout) 做超时兜底，
     * 超时即 cancel(true)，避免慢请求长期占用 worker。
     */
    @Bean(name = LLM_EXECUTOR)
    public ThreadPoolTaskExecutor llmExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("llm-call-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
