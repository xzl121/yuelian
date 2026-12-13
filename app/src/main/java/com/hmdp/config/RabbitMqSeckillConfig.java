package com.hmdp.config;

import com.hmdp.config.SeckillProperties;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 拓扑（仅 seckill.transport=rabbitmq 时生效）。
 *
 * <pre>
 * seckill.exchange (direct)
 *   ├─ order  → seckill.order.queue     ← 消费者监听这里
 *   └─ retry  → seckill.retry.queue     ← 没有消费者，消息在此 TTL 到期
 *                                        TTL 到期后经死信回到 order.queue（实现延迟重试）
 * seckill.dlx (direct)
 *   └─ dead   → seckill.dlq.queue       ← 重试耗尽的消息
 * </pre>
 *
 * 延迟重试用「TTL 队列 + 死信交换机」实现，不依赖 rabbitmq_delayed_message_exchange 插件——
 * 这是 RabbitMQ 原生的经典做法，也是必须理解的一个机制：
 * 队列没有消费者时消息不会被取走，只会静静等待 TTL 到期，然后按队列的死信配置投递。
 */
@Configuration
@ConditionalOnProperty(prefix = "seckill", name = "transport", havingValue = "rabbitmq")
public class RabbitMqSeckillConfig {

    public static final String EXCHANGE = "yuelian.seckill.exchange";
    public static final String DLX = "yuelian.seckill.dlx";

    public static final String ORDER_QUEUE = "yuelian.seckill.order.queue";
    public static final String RETRY_QUEUE = "yuelian.seckill.retry.queue";
    public static final String DLQ_QUEUE = "yuelian.seckill.dlq.queue";

    public static final String RK_ORDER = "order";
    public static final String RK_RETRY = "retry";
    public static final String RK_DEAD = "dead";

    private final SeckillProperties props;

    public RabbitMqSeckillConfig(SeckillProperties props) {
        this.props = props;
    }

    @Bean
    public DirectExchange seckillExchange() {
        // durable=true：broker 重启后交换器仍然存在
        return new DirectExchange(EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange seckillDlx() {
        return new DirectExchange(DLX, true, false);
    }

    @Bean
    public Queue seckillOrderQueue() {
        // 消费失败且无法重试时，消息投到 dlx/dead
        return QueueBuilder.durable(ORDER_QUEUE)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(RK_DEAD)
                .build();
    }

    @Bean
    public Queue seckillRetryQueue() {
        // 关键：这个队列刻意不安排消费者。
        // 消息在此等待 ttl 到期，再经死信回 order 队列 —— 这就是「延迟重试」。
        return QueueBuilder.durable(RETRY_QUEUE)
                .ttl((int) (props.getRetryDelaySeconds() * 1000L))
                .deadLetterExchange(EXCHANGE)
                .deadLetterRoutingKey(RK_ORDER)
                .build();
    }

    @Bean
    public Queue seckillDlqQueue() {
        return QueueBuilder.durable(DLQ_QUEUE).build();
    }

    @Bean
    public Binding seckillOrderBinding() {
        return BindingBuilder.bind(seckillOrderQueue()).to(seckillExchange()).with(RK_ORDER);
    }

    @Bean
    public Binding seckillRetryBinding() {
        return BindingBuilder.bind(seckillRetryQueue()).to(seckillExchange()).with(RK_RETRY);
    }

    @Bean
    public Binding seckillDlqBinding() {
        return BindingBuilder.bind(seckillDlqQueue()).to(seckillDlx()).with(RK_DEAD);
    }
}
