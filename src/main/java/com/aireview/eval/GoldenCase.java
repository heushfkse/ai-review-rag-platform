package com.aireview.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GoldenCase {

    private String id;
    @JsonProperty("kb_doc_titles")
    private List<String> kbDocTitles;
    private String query;
    private String code;
    private String language;
    @JsonProperty("expected_issue_types")
    private List<String> expectedIssueTypes;
}
