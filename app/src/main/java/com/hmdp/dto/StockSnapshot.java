package com.hmdp.dto;

import lombok.Data;

/**
 * 库存副本快照（Redis Hash 的读取视图）。
 *
 * 恒等式：total = remain + sold + 在途消息数
 *   remain  可抢余量，由预扣脚本独占修改
 *   sold    已确认落库的订单数
 *   在途     队列中 + 处理中 + 延迟重试中的消息数
 */
@Data
public class StockSnapshot {

    private Long activityId;

    private Integer total;

    private Integer remain;

    private Integer sold;

    private Long updatedAt;

    /** 副本是否存在（未预热时为 false） */
    private boolean present;
}
