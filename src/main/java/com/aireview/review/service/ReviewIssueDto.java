package com.aireview.review.service;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReviewIssueDto {

    /** HIGH / MEDIUM / LOW */
    private String severity;
    private String type;
    private Integer line;
    private String title;
    private String detail;
    private String suggestion;
    /** MODEL / RULE */
    private String source;
}
