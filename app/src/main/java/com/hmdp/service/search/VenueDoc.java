package com.hmdp.service.search;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

/**
 * 场馆搜索文档。
 *
 * 为什么用 ES 而不是 MySQL LIKE：
 *   LIKE '%瑜伽%' 无法用索引，全表扫描；ES 的倒排索引把「文档 → 词」建反向表，
 *   查询变成「词 → 文档」，配合分词器还能命中「瑜伽馆」「瑜伽课」这类同根词。
 *
 * 注意 indexName 不要用大写（ES 索引名规范）。
 */
@Data
@Document(indexName = "yuelian_venue", shards = 1, replicas = 0)
public class VenueDoc {

    @Id
    private Long id;

    @Field(type = FieldType.Text, analyzer = "standard")
    private String name;

    @Field(type = FieldType.Text, analyzer = "standard")
    private String address;

    /** 商圈等区域信息，用 keyword 便于精确聚合 */
    @Field(type = FieldType.Keyword)
    private String area;

    @Field(type = FieldType.Long)
    private Long typeId;

    @Field(type = FieldType.Integer)
    private Integer score;
}
