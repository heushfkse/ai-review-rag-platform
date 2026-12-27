package com.aireview.kb.retrieve;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("tb_retrieval_log")
public class RetrievalLog {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String taskId;
    private String queryHash;
    private Integer hitCount;
    private Double topScore;
    private Integer degraded;
    private Long latencyMs;
    private String chunkIds;
    private LocalDateTime createdAt;
}
