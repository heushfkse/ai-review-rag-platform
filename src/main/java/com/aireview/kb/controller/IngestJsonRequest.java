package com.aireview.kb.controller;

import jakarta.validation.constraints.NotBlank;

public record IngestJsonRequest(@NotBlank String name, @NotBlank String content) {
}
