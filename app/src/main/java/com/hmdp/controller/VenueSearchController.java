package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.service.search.VenueSearchService;
import com.hmdp.service.search.VenueDoc;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 场馆搜索接口（ES 未启用时返回 503，而不是假装成功）。
 *
 * 与 /venues/{venueId}/sessions 不冲突：这里路径深度不同，Spring MVC 能区分。
 */
@RestController
@RequestMapping("/venues")
public class VenueSearchController {

    private final ObjectProvider<VenueSearchService> searchServiceProvider;

    public VenueSearchController(ObjectProvider<VenueSearchService> searchServiceProvider) {
        this.searchServiceProvider = searchServiceProvider;
    }

    @GetMapping("/search")
    public Result search(@RequestParam("keyword") String keyword,
                         @RequestParam(value = "size", defaultValue = "10") int size) {
        VenueSearchService service = searchServiceProvider.getIfAvailable();
        if (service == null) {
            return Result.fail("搜索功能未启用（seckill.elasticsearch.enabled=false）");
        }
        List<VenueDoc> docs = service.search(keyword, size);
        return Result.ok(docs);
    }

    /**
     * 手动重建索引。生产环境应做成管理端 + 权限校验，这里仅便于演示。
     */
    @PostMapping("/search/reindex")
    public Result reindex() {
        VenueSearchService service = searchServiceProvider.getIfAvailable();
        if (service == null) {
            return Result.fail("搜索功能未启用（seckill.elasticsearch.enabled=false）");
        }
        return Result.ok("已重建 " + service.reindexAll() + " 条场馆索引");
    }
}
