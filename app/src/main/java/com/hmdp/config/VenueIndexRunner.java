package com.hmdp.config;

import com.hmdp.service.search.VenueSearchService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * ES 启用时，启动即重建一次场馆索引。
 *
 * 生产环境应改为「增量同步 + 定时全量对账」，
 * 这里用启动全量重建，保证索引与 MySQL 一致且能立刻搜到东西。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.elasticsearch", name = "enabled", havingValue = "true")
public class VenueIndexRunner implements ApplicationRunner {

    private final VenueSearchService venueSearchService;

    public VenueIndexRunner(VenueSearchService venueSearchService) {
        this.venueSearchService = venueSearchService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int count = venueSearchService.reindexAll();
            log.info("启动时场馆索引重建完成：{} 条", count);
        } catch (Exception e) {
            log.error("启动时重建场馆索引失败（ES 不可用？），搜索接口将不可用", e);
        }
    }
}
