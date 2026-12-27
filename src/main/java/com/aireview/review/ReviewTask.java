package com.aireview.review;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("tb_review_task")
public class ReviewTask {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String taskId;
    private String idempotencyKey;
    private String codeHash;
    private String language;
    private Long kbId;
    private String state;
    private Integer attempt;
    private String promptVersion;
    private String model;
    private Integer cached;
    private String errorMsg;
    private String resultJson;
    private Integer issueCount;
    private Long latencyMs;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime expireAt;
}
