package com.hmdp.service.search;

import com.hmdp.entity.Shop;
import com.hmdp.service.IShopService;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.index.query.QueryBuilders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.core.ElasticsearchRestTemplate;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.NativeSearchQueryBuilder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 场馆搜索（Elasticsearch）。
 *
 * 只在 seckill.elasticsearch.enabled=true 时生效。
 * 索引是「旁路」：不影响 MySQL 里的场馆数据，只是把数据同步一份到 ES 供查询。
 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "seckill.elasticsearch", name = "enabled", havingValue = "true")
public class VenueSearchService {

    private final ElasticsearchRestTemplate esTemplate;
    private final IShopService shopService;

    public VenueSearchService(ElasticsearchRestTemplate esTemplate, IShopService shopService) {
        this.esTemplate = esTemplate;
        this.shopService = shopService;
    }

    /**
     * 全量重建索引：从 MySQL 读场馆，写入 ES。
     *
     * 生产环境更常见的是「双写 + 定时全量对账」或 CDC（Canal/Debezium），
     * 这里用最简单的全量重建，够演示「索引与数据源同步」这件事。
     */
    public int reindexAll() {
        List<Shop> shops = shopService.list();
        List<VenueDoc> docs = new ArrayList<>(shops.size());
        for (Shop shop : shops) {
            VenueDoc doc = new VenueDoc();
            doc.setId(shop.getId());
            doc.setName(shop.getName());
            doc.setAddress(shop.getAddress());
            doc.setArea(shop.getArea());
            doc.setTypeId(shop.getTypeId());
            doc.setScore(shop.getScore());
            docs.add(doc);
        }
        if (!docs.isEmpty()) {
            esTemplate.save(docs);
        }
        log.info("场馆索引重建完成，共 {} 条", docs.size());
        return docs.size();
    }

    /**
     * 多字段全文搜索：名称 + 地址。
     *
     * multiMatch 会先分析查询词（standard 分词器），再在倒排索引里找交集，
     * 这是 LIKE '%x%' 做不到的——后者必须逐行扫描且无法利用索引。
     */
    public List<VenueDoc> search(String keyword, int size) {
        NativeSearchQueryBuilder builder = new NativeSearchQueryBuilder()
                .withQuery(QueryBuilders.multiMatchQuery(keyword, "name", "address"))
                .withPageable(PageRequest.of(0, Math.max(1, Math.min(size, 50))));

        SearchHits<VenueDoc> hits = esTemplate.search(builder.build(), VenueDoc.class);
        List<VenueDoc> result = new ArrayList<>();
        for (SearchHit<VenueDoc> hit : hits) {
            result.add(hit.getContent());
        }
        return result;
    }
}
