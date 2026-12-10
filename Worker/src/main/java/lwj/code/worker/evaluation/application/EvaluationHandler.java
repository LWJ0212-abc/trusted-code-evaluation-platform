package lwj.code.worker.evaluation.application;

import com.rabbitmq.client.Channel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.worker.evaluation.api.ServerTaskFactClient;
import lwj.code.worker.evaluation.api.dto.TaskFact;
import lwj.code.worker.evaluation.application.exception.*;
import lwj.code.worker.evaluation.domain.ValidationResult;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEvent;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEventValidator;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedPayload;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class EvaluationHandler {

    private final EvaluationRequestedEventValidator eventValidator;
    private final ServerTaskFactClient client;
    private final EvaluationTaskReceiver receiver;

    //*监听评估任务
    @RabbitListener(queues = "${tcep.rabbitmq.evaluation-requested-queue}")
    public void handleEvaluationTask(
            Message message,
            Channel channel
    ) {
        //* 获取deliveryTag
        long deliveryTag=message.getMessageProperties().getDeliveryTag();
        //*1.转化为字符串
        String rawMessage=new String(message.getBody(), StandardCharsets.UTF_8);
        final ValidationResult validatedResult;
        try {
            validatedResult = eventValidator.validate(rawMessage);
        } catch (IllegalArgumentException exception) {
            log.warn("收到不符合契约的 evaluation.requested 消息，送入 DLQ", exception);
            throw new AmqpRejectAndDontRequeueException("Invalid evaluation.requested event", true,exception);
        }
        //*2. 校验通过后，用事件中的 evaluationTaskId 调用 ServerTaskFactClient
        EvaluationRequestedEvent event=validatedResult.event();
        if (event==null) {
            throw new AmqpRejectAndDontRequeueException("消息中不存在相关任务",true,null);
        }
        try {
            //*3. 比较 Server 返回的任务 ID、提交 ID、内容版本和 revision，并确认任务可接收。
            TaskFact fact = client.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId()));
            verifyServerFact(event, fact);
            String payloadSha256= validatedResult.payloadSha256();
            receiver.receive(event, payloadSha256);
            // 本地 Inbox/task 事务成功提交后才确认 RabbitMQ 消息。
            channel.basicAck(deliveryTag, false);
        } catch (PermanentMessageException e) {
            throw new AmqpRejectAndDontRequeueException("Server 中不存在该评测任务",true, e);
        } catch (RetryableServerException e) {
            throw e; // 交给监听器重试策略，不 ACK
        }catch (TaskFactMismatchException|InboxEventConflictException e){
            log.warn("任务事实冲突，消息送入 DLQ，eventId={}", event.eventId(), e);
            throw new AmqpRejectAndDontRequeueException("任务事实冲突", true,e);
        }catch (ServerAuthenticationException e){
            log.error("Worker 调用 Server 认证失败，检查 OAuth2 凭据、scope 和 audience；eventId={}",
                    event.eventId(), e);
            throw new AmqpRejectAndDontRequeueException("Server 认证失败",true, e);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }
    private void verifyServerFact(EvaluationRequestedEvent event, TaskFact fact) {
        if (fact == null) {
            throw new TaskFactMismatchException("Server 未返回任务事实");
        }

        EvaluationRequestedPayload payload = event.payload();

        if (!Objects.equals(payload.evaluationTaskId(), fact.evaluationTaskId())) {
            throw new TaskFactMismatchException("evaluation_task_id 与 Server 事实不一致");
        }

        if (!Objects.equals(payload.submissionId(), fact.submissionId())) {
            throw new TaskFactMismatchException("submission_id 与 Server 事实不一致");
        }

        if (!Objects.equals(payload.contentVersion(), fact.contentVersion())) {
            throw new TaskFactMismatchException("content_version 与 Server 事实不一致");
        }

        if (!sameRevision(event.aggregateRevision(), fact.revision())) {
            throw new TaskFactMismatchException("aggregate_revision 与 Server 事实不一致");
        }

        if (!"PENDING".equals(fact.status())) {
            throw new TaskFactMismatchException("Server 任务状态不是 PENDING");
        }

        if (!fact.workerReceivable()) {
            throw new TaskFactMismatchException("Server 当前不允许接收此任务");
        }
    }

    private boolean sameRevision(String eventRevision, String serverRevision) {
        try {
            return new BigInteger(eventRevision).equals(new BigInteger(serverRevision));
        } catch (NumberFormatException | NullPointerException exception) {
            return false;
        }
    }
}
