package lwj.code.server.outbox.infrastructure.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@RequiredArgsConstructor
@Slf4j
public class RabbitTopologyConfiguration {
// ================== 交换机 (Exchanges) ==================

    // 主业务交换机：用于接收 "评估 (evaluation)" 相关的正常业务事件消息
    protected static final String EVENTS_EXCHANGE = "evaluation.events";

    // 死信交换机 (DLX - Dead Letter Exchange)：当消息处理失败(被Nack且不重回队列)、被拒绝或过期时，消息会被自动路由到此交换机
    protected static final String DEAD_LETTER_EXCHANGE = "evaluation.events.dlx";

    // ================== 队列 (Queues) ==================

    // 业务队列：绑定到主业务交换机，用于排队等待消费者处理 "evaluation requested (评估请求)" 的消息（v1代表队列版本控制）
    protected static final String REQUESTED_QUEUE = "evaluation.requested.v1";

    // 死信队列 (DLQ - Dead Letter Queue)：绑定到死信交换机，专门用来存储从 REQUESTED_QUEUE 淘汰下来的异常/失败消息，便于后续人工排查或补偿重试
    protected static final String REQUESTED_DLQ = "evaluation.requested.v1.dlq";

    // ================== 路由键 (Routing Keys) ==================

    // 主业务路由键：生产者发送消息到 EVENTS_EXCHANGE 时携带此键，交换机根据它将消息投递到对应的 REQUESTED_QUEUE
    protected static final String REQUESTED_ROUTING_KEY = "evaluation.requested";

    // 死信路由键：在配置 REQUESTED_QUEUE 时，会指定死信路由键。当消息成为死信进入 DEAD_LETTER_EXCHANGE 时，会带着这个键路由到 REQUESTED_DLQ
    protected static final String REQUESTED_DEAD_ROUTING_KEY = "evaluation.requested.dead";



    @Bean
    public TopicExchange evaluationEventsExchange(){
        log.info("创建Topic 交换机");
        return new TopicExchange(
                EVENTS_EXCHANGE,
                true,
                false
        );
    }

    @Bean
    public TopicExchange evaluationDeadLetterExchange(){
        return new TopicExchange(
                DEAD_LETTER_EXCHANGE,
                true,
                false
        );
    }

    @Bean
    public Queue evaluationRequestedQueue(){
        return QueueBuilder
                .durable(REQUESTED_QUEUE)
                .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE) //指定死信交换机（DLX）
                .withArgument("x-dead-letter-routing-key", REQUESTED_DEAD_ROUTING_KEY) //指定死信路由键（DLK）。
                .build();
    }

    @Bean
    public Queue evaluationRequestedDlq() {
        return QueueBuilder.durable(REQUESTED_DLQ).build();
    }


    @Bean
    public Binding evaluationRequestedBinding(
          @Qualifier("evaluationRequestedQueue") Queue que,
          @Qualifier("evaluationEventsExchange") TopicExchange exchange
    ){
        return BindingBuilder
                .bind(que)
                .to(exchange)
                .with(REQUESTED_ROUTING_KEY);
    }


    @Bean
    public Binding evaluationRequestedDlqBinding(
            @Qualifier("evaluationRequestedDlq") Queue queue,
            @Qualifier("evaluationDeadLetterExchange") TopicExchange exchange
    ) {
        return BindingBuilder.bind(queue)
                .to(exchange)
                .with(REQUESTED_DEAD_ROUTING_KEY);
    }
}
