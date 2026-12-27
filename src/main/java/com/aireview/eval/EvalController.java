package com.aireview.eval;

import com.aireview.common.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "评测")
@RestController
@RequestMapping("/api/eval")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @Operation(summary = "跑内置评测集（mode=retrieval|full）")
    @PostMapping("/run")
    public ApiResponse<EvalReport> run(@RequestParam(defaultValue = "retrieval") String mode,
                                       @RequestParam(defaultValue = "10") int limit,
                                       @RequestParam(required = false) Long kbId) {
        return ApiResponse.ok(evalService.run(mode, limit, kbId));
    }
}
