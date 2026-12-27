package com.aireview.kb;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("tb_kb_chunk")
public class KbChunk {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long kbId;
    private Long docId;
    private Integer seq;
    private String headingPath;
    private String content;
    private String keywords;
    private Integer tokenEstimate;
    /** JSON 数组字符串，如 [0.12,-0.03,...] */
    private String embedding;
    private Integer embeddingDim;
    private LocalDateTime createdAt;
}
