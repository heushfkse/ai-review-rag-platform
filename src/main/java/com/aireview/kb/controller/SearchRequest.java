package com.aireview.kb.controller;

import jakarta.validation.constraints.NotBlank;

public record SearchRequest(@NotBlank String query, Integer topK) {
}
