package com.aireview.review.controller;

import jakarta.validation.constraints.NotBlank;

public record ReviewSubmitRequest(@NotBlank String code, String language, Long kbId, String promptVersion) {
}
