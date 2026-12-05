# Worker 后续开发步骤与验收大纲

## 1. 当前起点

Worker 数据库已经建立 `worker_inbox_event` 和 `worker_task` 两张表。当前代码还没有完成事件 DTO、Schema 校验、持久化适配器、RabbitMQ Listener 和消费事务，因此 M0-B 的 Worker 接收闭环尚未完成。

本计划依据以下文档：

- `Server/docs/事件契约.json`
- `Server/docs/提交评测事件契约开发指南.md`
- `Server/docs/m0-b/02-M0-B阶段进度与后续计划.md`
- `Server/docs/后续开发步骤与实施计划.md`
- `Worker/docs/worker-database-design.md`

当前阶段只完成 `evaluation.requested` 的可靠接收和本地登记，不执行用户代码，不实现评分，不发布 `result.accepted`。

## 2. 总体路线

```text
表结构核对
  -> Server 任务事实查询接口
  -> Worker 事件 DTO 和 Schema 校验
  -> Worker Inbox/Task 事务
  -> RabbitMQ 手动 ACK 和失败处理
  -> 重复、回滚、崩溃窗口测试
  -> Worker 任务领取、租约和执行器
  -> 结果持久化、Worker Outbox、result.accepted
  -> Server Inbox、评分和运行治理
```

每一阶段完成验收后再进入下一阶段。不要通过提前增加状态值来宣称后续阶段已经完成。

## 3. 阶段 0：核对数据库和配置

### 工作内容

1. 使用 `SHOW CREATE TABLE worker_inbox_event` 和 `SHOW CREATE TABLE worker_task` 核对实际表结构。
2. 确认主键、唯一键、状态约束和 `aggregate_revision` 类型与 `Worker/docs/worker-database-design.md` 一致。
3. 确认 Worker 使用 `code_platform_worker` 和 `worker` 账号，不连接 Server 的 `code_platform` 业务表。
4. 确认 RabbitMQ 的虚拟主机、队列名、routing key 与 Server 拓扑一致。
5. 确认 `Worker/.env` 中密码仍是本地占位值，真实环境通过外部密钥注入。

### 产出

- 一份实际表结构核对记录；
- Worker 能启动并连接 Worker 数据库；
- Worker 能连接 RabbitMQ，但还没有业务 Listener。

### 验收

- 应用启动不会连接错误 schema；
- RabbitMQ 使用手动 ACK 配置；
- 表结构不存在跨库外键。

## 4. 阶段 1：冻结 Server 任务事实查询接口

Worker 不能直接查询 Server 数据库。先在 Server 和 Worker 之间固定一个受控的内部查询接口，再实现消费者。

### 建议接口职责

接口只返回核验 Worker 必需的权威事实，例如：

- `evaluation_task_id`；
- `submission_id`；
- `content_version`；
- 当前 `revision`；
- 当前任务状态；
- 任务是否允许被 Worker 接收。

接口不返回源代码正文、对象存储长期凭据或完整日志。源码读取应留到任务领取阶段，通过任务级短期授权和对象访问代理完成。

### 必须固定的规则

- `evaluation_task_id` 必须存在；
- `submission_id` 必须属于该 task；
- `content_version` 必须匹配；
- `aggregate_id` 必须等于 payload 中的 `evaluation_task_id`；
- `aggregate_revision` 过期、相等或领先时的处理方式必须明确。

对于本阶段，建议“引用不匹配”进入隔离/DLQ；重复事件由 Inbox 幂等处理；没有状态覆盖动作的旧 revision 不得覆盖 Worker 已登记事实。

### 验收

- Server 有内部接口契约和错误码；
- Worker 有 HTTP 客户端适配器和超时配置；
- Server 暂时不可用时不会 ACK 消息。

## 5. 阶段 2：实现 Worker 事件 DTO 和运行时契约校验

### 工作内容

1. 在 Worker 内定义自己的 `EvaluationRequestedEvent` 和 payload record，不复用 Server Java 类。
2. 使用 snake_case 映射字段。
3. 按 `Server/docs/事件契约.json` 校验完整 JSON，而不是只依赖 Jackson 反序列化。
4. 校验 `event_type`、`schema_version`、UUID、UTC 时间、revision 字符串和 `batch_id` null 规则。
5. 校验 `additionalProperties: false`，拒绝 v1 未定义字段。
6. 计算 payload SHA-256，写入 `worker_inbox_event.payload_sha256`。

### 依赖和资源

Worker 需要运行时 JSON Schema 校验能力，并将契约 Schema 和必要 fixture 作为可版本化资源使用。Server 当前的 Schema 校验依赖是测试作用域，不能直接假设 Worker 已经拥有该能力。

### 非法消息处理

- 缺字段、未知事件类型、未知版本、格式错误：不产生业务副作用，进入隔离/DLQ；
- 同一 `event_id` 携带不同 payload：记录安全诊断，进入隔离/DLQ；
- 数据库、Server 接口或 RabbitMQ 的暂时故障：不 ACK，按有界重试策略恢复。

### 验收

- 合法 fixture 可以解析并通过 Schema；
- 缺字段、错误 UUID、错误 revision、额外字段和未知版本测试失败；
- `occurred_at` 的 UTC `Z` 规则有测试；
- `aggregate_id` 与 payload task ID 关系有业务校验测试。

## 6. 阶段 3：实现 Inbox 和本地任务接收事务

### 推荐模块划分

- `evaluation.infrastructure.contract`：事件 DTO 和校验器；
- `evaluation.application`：接收事件用例和幂等决策；
- `evaluation.infrastructure.persistence`：JdbcTemplate/MyBatis 适配器；
- `evaluation.infrastructure.messaging`：RabbitMQ Listener 和 ACK 编排。

Worker 当前已有 Spring JDBC 依赖；除非项目另行决定引入 MyBatis，否则优先使用 `JdbcTemplate` 实现两个表的持久化适配器，避免为两张表增加一层无必要的框架配置。

### 事务流程

```text
RabbitMQ message
  -> 解析并校验事件
  -> 查询 Server 任务事实
  -> BEGIN Worker transaction
       INSERT worker_inbox_event
       INSERT worker_task
     COMMIT
  -> basicAck
```

### 幂等决策

- Inbox 首次插入成功：继续创建 `worker_task`；
- Inbox 主键冲突且摘要相同：视为重复投递，不重复创建任务，ACK；
- Inbox 主键冲突但摘要不同：视为事件内容冲突，隔离并告警；
- `worker_task.evaluation_task_id` 冲突：核对现有记录，不能无条件覆盖；
- 任一数据库操作失败：事务回滚，不 ACK。

### 验收

- Inbox 和 `worker_task` 在同一个数据库事务中提交；
- 同一事件只产生一条本地任务；
- Worker 不创建 Server submission 或 evaluation task；
- Worker 不持有数据库事务等待 RabbitMQ 网络操作。

## 7. 阶段 4：完成 RabbitMQ Listener 和失败处理

### 工作内容

1. 声明或校验 `evaluation.requested.v1` 队列绑定；
2. 使用 `@RabbitListener` 或等价 Listener，明确绑定配置中的队列名；
3. 保持 `acknowledge-mode: manual`；
4. 事务成功后调用 `basicAck`；
5. 暂时性故障不 ACK，并使用有界 requeue/重试；
6. 非法消息和不可恢复引用错误进入 DLQ，不形成无限 requeue 热循环；
7. 记录 `event_id`、`trace_id`、错误分类和耗时，但日志不得输出源码或凭据。

### 验收

- 合法消息可以从 RabbitMQ 进入两张 Worker 表；
- 数据库不可用时消息仍留在可重投路径；
- 非法消息不会写入任务表并可在 DLQ 观察；
- Listener 的 ACK 时机可以通过测试验证。

## 8. 阶段 5：完成故障和契约测试

必须覆盖以下场景：

1. 合法消息首次消费：Inbox 一条、Worker task 一条、ACK 一次；
2. 相同 `event_id` 重复投递：不产生第二条 task，ACK；
3. 同一 `event_id` 不同 payload：拒绝并告警；
4. Inbox 插入成功但 task 插入失败：事务回滚，消息不 ACK；
5. task 插入成功前数据库连接中断：消息不 ACK；
6. 数据库事务提交后、ACK 前进程中断：重投后幂等 ACK；
7. Server 权威事实不存在或版本不匹配：不写本地任务，进入隔离；
8. RabbitMQ 重启：持久消息可恢复；
9. 并发消费者处理同一事件：数据库唯一约束保证只有一次副作用。

完成这些测试后，才可以把 M0-B 的 Worker Inbox 消费阶段标记为完成。

## 9. 阶段 6：Worker 任务领取和执行

这是 Inbox 闭环完成后的下一阶段，不应与阶段 3 混写。

### 工作内容

- 设计 `worker_task_attempt` 或等价执行尝试表；
- 原子领取 `QUEUED` 任务；
- 设置 lease owner、lease until、lease token/fencing token；
- heartbeat 续租；
- 租约过期回收；
- 只对基础设施故障执行有界重试和退避；
- 将用户代码放入隔离执行器，限制 CPU、内存、进程、磁盘、网络和时间。

### 验收

- 并发 Worker 不会同时持有同一个有效租约；
- 旧 Worker 的迟到写入被 fencing token 拒绝；
- 编译错误、答案错误、超时和安全拦截作为可信代码结果保存；
- 基础设施故障与用户代码结果分开处理；
- 沙箱结束后临时资源得到清理。

## 10. 阶段 7：结果持久化和可靠回传

### 工作内容

1. Worker 本地保存评测结果和任务终态；
2. 在同一事务中写入 Worker Outbox；
3. 通过已有 RabbitMQ Relay 机制发布 `result.accepted`；
4. Server 侧新增 Inbox，按 `(consumer_name, event_id)` 去重；
5. Server 核验 task、result、content version、digest 和 batch 引用；
6. 按状态机更新 Server submission 和 evaluation task。

没有可信结果的基础设施失败不能发布 `result.accepted`，也不能伪装成零分。

### 验收

- 重复或延迟结果不会覆盖已确认事实；
- 结果、任务终态和 Worker Outbox 事务一致；
- Worker 不直接写 Server 数据库；
- Server 数据库暂时不可用时结果事件可以恢复处理。

## 11. 阶段 8：运行治理和最终验收

补充指标、告警和故障演练：

- Worker Inbox 重复率和失败率；
- RabbitMQ 主队列、DLQ 深度；
- Outbox 积压和最老事件年龄；
- Publisher Confirm 延迟；
- 长时间处于 `QUEUED`、`RUNNING` 或租约过期的任务；
- 重试耗尽和 `DEAD_LETTER` 数量。

最终端到端验收应覆盖：

```text
Server 提交事务
  -> Server Outbox
  -> Relay Publisher Confirm
  -> RabbitMQ
  -> Worker Inbox + worker_task
  -> Worker 执行尝试
  -> Worker 结果 + Outbox
  -> result.accepted
  -> Server Inbox 和状态更新
```

只有 Worker Inbox 闭环、执行闭环、结果回传和关键故障场景都通过后，才可以把 M0-B 标记为完成。

## 12. 当前立即执行清单

- [ ] 核对两张实际表的 DDL、唯一键和索引；
- [ ] 冻结 Server 任务事实查询接口；
- [ ] 在 Worker 添加事件 DTO 和运行时 Schema 校验；
- [ ] 实现 Inbox、Worker task 的持久化适配器；
- [ ] 实现消费事务和手动 ACK；
- [ ] 实现非法消息、暂时故障和 DLQ 处理；
- [ ] 添加重复投递、事务回滚和 ACK 前崩溃测试；
- [ ] 通过本阶段验收后，再开始任务租约和沙箱设计。
