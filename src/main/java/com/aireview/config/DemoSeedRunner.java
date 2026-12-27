package com.aireview.config;

import com.aireview.kb.KbInfo;
import com.aireview.kb.controller.CreateKbRequest;
import com.aireview.kb.controller.IngestResult;
import com.aireview.kb.service.KbService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * dev 演示数据初始化：app.seed-demo=true 时建 demo 知识库并导入 eval/kb-seed 下的示例文档。
 * 已存在同名知识库/同内容文档会跳过（依赖 content_hash 唯一键）。
 */
@Component
@ConditionalOnProperty(name = "app.seed-demo", havingValue = "true")
public class DemoSeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSeedRunner.class);
    private static final String KB_NAME = "研发规范知识库";

    private final KbService kbService;

    public DemoSeedRunner(KbService kbService) {
        this.kbService = kbService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            KbInfo kb = kbService.findByName(KB_NAME);
            if (kb == null) {
                kb = kbService.create(new CreateKbRequest(KB_NAME, "Java 编码规范 / 历史缺陷案例 / SQL 安全规范（演示数据）"));
            }
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath:eval/kb-seed/*.md");
            int imported = 0;
            for (Resource resource : resources) {
                String name = resource.getFilename();
                String content = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                IngestResult result = kbService.ingest(kb.getId(), name, content);
                if (!result.duplicated()) {
                    imported++;
                }
            }
            log.info("demo 知识库就绪 kbId={} 新导入文档={} 共扫描={}", kb.getId(), imported, resources.length);
        } catch (Exception e) {
            log.warn("demo 数据初始化失败（不影响服务启动）: {}", e.getMessage());
        }
    }
}
