package com.aireview;

import org.mybatis.spring.annotation.MapperScan;
import org.apache.ibatis.annotations.Mapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan(basePackages = "com.aireview", annotationClass = Mapper.class)
public class AiReviewRagApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiReviewRagApplication.class, args);
    }
}
