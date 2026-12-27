package com.aireview.review;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("tb_review_citation")
public class ReviewCitation {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String taskId;
    private Long chunkId;
    private Long docId;
    private Double score;
    private Integer rankNo;
}
