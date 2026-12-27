package com.aireview.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI aiReviewOpenApi() {
        return new OpenAPI().info(new Info()
                .title("AI Review RAG Platform")
                .description("企业级研发知识库 + 智能代码审查（Spring Boot 3 单体）")
                .version("1.0.0"));
    }
}
