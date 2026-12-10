# M0-B RabbitMQ 拓扑配置指南

## 1. 目标和边界

本指南记录评测事件 RabbitMQ 拓扑和连接配置。拓扑创建成功不等于提交事件已经发布；事件是否可靠发布由 Outbox Relay 的 Publisher Confirm 和 Outbox 状态记录判断。当前 Server 已有 Relay 基础实现，Worker 消费端仍待实现。

本指南适用于当前 M0-B 的 `evaluation.requested` 事件。事件名称、字段和版本以根目录 `docs/事件契约.json` 为准，不在 RabbitMQ 配置中重新定义 JSON 契约。

## 2. 为什么先固定拓扑

提交事务写入 MySQL 后，Outbox Relay 需要一个稳定、可重复声明的交换机和队列。如果每个应用实例临时创建不同名称的资源，会出现事件无法路由、消费者漏收或重启后拓扑不一致的问题。

RabbitMQ 只负责传输和缓冲消息，MySQL 仍然是提交、评测任务和 Outbox 的事实来源。RabbitMQ 消息丢失或重复时，Relay 依靠 Outbox 重试，消费者依靠稳定 `event_id` 做幂等；不能把 RabbitMQ 队列当作业务状态表。

## 3. 推荐拓扑

### 3.1 资源命名

| 资源 | 开发/测试名称 | 作用 |
| --- | --- | --- |
| 主交换机 | `evaluation.events` | 接收所有评测领域事件并按 routing key 路由 |
| 评测请求队列 | `evaluation.requested.v1` | 暂存待 Worker 消费的评测请求 |
| 死信交换机 | `evaluation.events.dlx` | 接收无法继续自动处理的消息 |
| 死信队列 | `evaluation.requested.v1.dlq` | 保存超过重试上限或不可恢复的评测请求 |
| 主 routing key | `evaluation.requested` | 与事件契约的 `event_type` 保持一致 |
| 死信 routing key | `evaluation.requested.dead` | 将主队列死信路由到 DLQ |

生产环境可以在名称中加入环境前缀，例如 `prod.evaluation.events`，但 Server、Relay、Worker 和运维脚本必须使用同一套配置，不能依赖代码中的隐式拼接。

### 3.2 交换机

`evaluation.events` 使用 durable `topic` exchange。topic exchange 可以在不改变现有队列的情况下增加 `result.accepted` 等后续事件；当前只绑定 `evaluation.requested`。

`evaluation.events.dlx` 同样使用 durable `topic` exchange，专门接收死信。DLX 不与主交换机混用，避免运维处理失败消息时误路由回正常消费链路。

### 3.3 队列

`evaluation.requested.v1` 使用 durable queue。生产集群优先使用 quorum queue，以便节点故障后仍有副本可恢复；单节点开发环境可以使用普通 durable queue，但不能把开发配置当成生产高可用保证。

主队列设置 dead-letter exchange 为 `evaluation.events.dlx`，dead-letter routing key 为 `evaluation.requested.dead`。具体消息 TTL、最大长度和最大字节数按部署容量确定，并配套监控告警；不要在没有容量依据时设置过小的上限导致正常高峰大量死信。

`evaluation.requested.v1.dlq` 也是 durable queue，不再配置自动回流。死信必须经过人工审计、修复和显式重放，避免失败消息无限循环。

### 3.4 绑定关系

```text
evaluation.events
  -- evaluation.requested --> evaluation.requested.v1

evaluation.events.dlx
  -- evaluation.requested.dead --> evaluation.requested.v1.dlq
```

当前不要使用 `#` 或过宽的通配 routing key。精确绑定可以防止未来新增事件时误投递到不兼容的消费者队列；新增事件应显式增加自己的队列和绑定。

## 4. 消息和安全约束

1. Relay 发布时使用 persistent delivery mode。
2. RabbitMQ message ID 设置为 Outbox 的 `event_id`，保持重试和重投不变。
3. correlation ID 可以设置为事件的 `trace_id`，用于链路追踪，不作为授权凭证。
4. 消息体使用事件契约定义的版本化信封和 payload，不携带源代码、凭证或临时对象存储签名 URL。
5. RabbitMQ 用户使用最小权限：Relay 只需要向主交换机发布，Worker 只需要消费评测队列并必要时拒绝/重新入队，运维账号才允许管理拓扑。
6. 生产环境使用 TLS 和外部密钥配置；用户名、密码和证书不能提交到仓库。

## 5. 应用配置建议

使用 Spring AMQP 时，连接参数应通过环境配置提供，例如：

```yaml
spring:
  rabbitmq:
    addresses: ${RABBITMQ_ADDRESSES}
    username: ${RABBITMQ_USERNAME}
    password: ${RABBITMQ_PASSWORD}
    virtual-host: ${RABBITMQ_VHOST:/evaluation}
    publisher-confirm-type: correlated
    publisher-returns: true
    template:
      mandatory: true
    listener:
      simple:
        acknowledge-mode: manual
```

`publisher-confirm-type: correlated` 用于判断 broker 是否确认接收；`mandatory: true` 和 returns 用于发现消息没有路由到任何队列。它们只能说明 RabbitMQ 投递结果，不能直接把 Outbox 标记为已发布，Relay 仍需按 `event_id` 和租约令牌条件更新数据库。

拓扑配置应在应用启动时幂等声明，或者由独立部署脚本声明。应用声明使用固定名称、durable 属性和一致参数；同名资源参数不一致时 RabbitMQ 会拒绝声明，部署应立即失败并告警，不能静默创建另一个名称相近的资源。

## 6. 配置实施步骤

### 步骤 1：确认 RabbitMQ 实例

确认目标实例的版本、地址、虚拟主机、TLS 要求和账号权限。开发环境可以使用本地 Docker RabbitMQ；生产环境需要确认集群节点、quorum queue 支持、磁盘水位和权限策略。

### 步骤 2：声明 DLX 和 DLQ

先声明 `evaluation.events.dlx`，再声明 `evaluation.requested.v1.dlq`，最后创建 DLX 到 DLQ 的绑定。先建立死信目的地可以避免主队列声明了死信参数但目标不存在。

### 步骤 3：声明主 Exchange 和主队列

声明 durable `evaluation.events`，再声明 durable `evaluation.requested.v1`，为主队列设置 DLX 参数和容量策略。生产环境若使用 quorum queue，应在声明参数中固定队列类型，不能运行中随意切换。

### 步骤 4：建立主绑定

将 `evaluation.events` 以 routing key `evaluation.requested` 绑定到 `evaluation.requested.v1`。随后发布一条测试消息，确认只进入目标队列，不进入 DLQ。

### 步骤 5：验证重启和死信行为

重启 RabbitMQ 后确认未确认的持久消息仍在主队列；使用受控测试消息验证 reject/dead-letter 能到达 DLQ。不要用真实提交事件做破坏性测试，以免污染业务数据。

## 7. 验收测试

拓扑配置完成后，至少验证以下场景：

| 场景 | 预期结果 |
| --- | --- |
| 重复执行拓扑声明 | 成功且不创建重复资源 |
| 发布 `evaluation.requested` | 消息进入 `evaluation.requested.v1` |
| 使用未知 routing key 发布 | 触发 mandatory return，可被 Relay 记录为不可路由 |
| 主队列消息被拒绝并死信 | 消息进入 `evaluation.requested.v1.dlq` |
| RabbitMQ 重启 | durable 队列和未确认持久消息恢复 |
| 无管理权限账号声明拓扑 | 被拒绝，证明权限边界生效 |
| 使用错误 vhost 或凭据 | 连接失败并产生可观察错误 |

这些测试只验收 RabbitMQ 拓扑和传输基础设施，不验证 Outbox 状态更新。Outbox Relay 的原子领取、Publisher Confirm 处理、重试退避和 `PUBLISHED` 更新由 Server 侧 Relay 测试覆盖；后续仍需通过 Worker 消费测试验证 Inbox 去重和手动 ACK。

## 8. 完成标准

- Exchange、Queue、Binding、DLX 和 DLQ 名称、类型及 durable 属性已经固定。
- Server/Relay/Worker 使用同一份外部化配置，未把凭据写入代码或仓库。
- `evaluation.requested` 可以正确路由到版本化 Worker 队列。
- 不可路由消息、拒绝消息和 DLQ 深度可观察。
- RabbitMQ 重启不会让已确认前的持久消息无声丢失。
- 拓扑配置可重复声明，`evaluation.requested` 目标队列明确为 Worker 消费队列。

## 9. Relay 发布流程

本阶段不在 RabbitMQ 中记录业务成功状态。Relay 的正确顺序是：

1. 在 MySQL 中原子领取 `PENDING` 或租约已过期的 Outbox 事件。
2. 在数据库事务之外，以同一 `event_id` 向 `evaluation.events` 发布。
3. 同时处理 Publisher Confirm 和 mandatory return。
4. 只有确认成功且没有退回时，才按 `event_id + claim_token` 将 Outbox 更新为 `PUBLISHED`。
5. 结果不确定时保留可重试状态，允许使用同一 `event_id` 重发；消费者必须通过 Inbox 去重。

这样设计是为了处理“RabbitMQ 已接收但 Relay 在更新数据库前崩溃”的窗口，并避免数据库状态和消息代理出现无法恢复的双写不一致。
