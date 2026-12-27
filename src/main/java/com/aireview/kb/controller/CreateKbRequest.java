package com.aireview.kb.controller;

import jakarta.validation.constraints.NotBlank;

public record CreateKbRequest(@NotBlank String name, String description) {
}
