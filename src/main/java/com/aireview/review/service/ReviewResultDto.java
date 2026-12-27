package com.aireview.review.service;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class ReviewResultDto {

    private String summary;
    private Integer score;
    private List<ReviewIssueDto> issues = new ArrayList<>();
    private List<CitationDto> citations = new ArrayList<>();
    /** true 表示结果来自降级路径（检索为空 / 模型不可用走规则兜底） */
    private Boolean degraded = Boolean.FALSE;
    private String degradedReason;
    private Integer maskedCount = 0;
}
