package com.aireview.review.service;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CitationDto {

    private Long chunkId;
    private Long docId;
    private String docName;
    private String headingPath;
    private Double score;
    private Integer rankNo;
}
