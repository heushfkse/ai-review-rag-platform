package com.aireview.kb;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("tb_kb_document")
public class KbDocument {

    public static final String STATUS_INGESTED = "INGESTED";
    public static final String STATUS_FAILED = "FAILED";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long kbId;
    private String name;
    private String sourceType;
    private String contentHash;
    private Integer charCount;
    private Integer chunkCount;
    private String status;
    private LocalDateTime createdAt;
}
