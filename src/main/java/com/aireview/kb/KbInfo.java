package com.aireview.kb;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("tb_kb")
public class KbInfo {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String description;
    private String embeddingProvider;
    private Integer embeddingDim;
    private LocalDateTime createdAt;
}
