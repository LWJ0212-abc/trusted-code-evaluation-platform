# Worker 数据库设计

## 1. 设计范围

本文定义 Worker 消费 `evaluation.requested` v1 事件所需的最小本地持久化模型。

当前范围包括：

- Worker 独立数据库和数据库账号；
- Inbox 去重记录；
- Worker 本地任务接收记录；
- 重复投递、事务提交和 RabbitMQ ACK 的一致性约束。

当前不包括任务执行租约、heartbeat、fencing token、沙箱结果、评分结果和 `result.accepted`。这些内容属于后续 Worker 执行阶段，不能提前混入 Inbox 表。

## 2. 数据库边界

Worker 不直接写 Server 的 `code_platform` 数据库表。开发环境可以复用同一个 MySQL 实例，但使用独立 schema 和账号：

| 项目 | Server | Worker |
| --- | --- | --- |
| schema | `code_platform` | `code_platform_worker` |
| 账号 | `coder` | `worker` |
| 宿主机端口 | `3309` | `3309` |

在业务 MySQL 上初始化 Worker 数据库：

```sql
CREATE DATABASE IF NOT EXISTS `code_platform_worker`
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'worker'@'%'
  IDENTIFIED BY 'worker_password';

ALTER USER 'worker'@'%' IDENTIFIED BY 'worker_password';
GRANT ALL PRIVILEGES ON `code_platform_worker`.* TO 'worker'@'%';
FLUSH PRIVILEGES;
```

`worker_password` 只适用于本地开发。真实环境必须通过密钥管理系统注入，不能提交真实凭据。

## 3. 事务模型

Worker 消费一条合法事件时，必须在同一个本地数据库事务中完成：

1. 校验事件信封、Schema 版本和任务引用关系；
2. 向 `worker_inbox_event` 写入 `(consumer_name, event_id)`；
3. 向 `worker_task` 写入本地任务接收记录；
4. 提交事务；
5. 提交成功后手动 ACK RabbitMQ。

如果数据库事务回滚，消息不能 ACK。RabbitMQ 可以重新投递；重新投递时 Inbox 唯一键识别重复事件，Worker 只 ACK，不重复创建本地任务。

Worker 不因为 RabbitMQ 已经投递就认为评测完成。`worker_inbox_event` 只表示指定消费者已经持久化接收事实，`worker_task` 才表示 Worker 已登记后续调度任务。

## 4. 表一：`worker_inbox_event`

### 4.1 职责

该表是 Worker 消费者的幂等事实表。它不保存任务执行状态，也不替代 RabbitMQ 或 `worker_task`。

### 4.2 建议结构

```sql
CREATE TABLE IF NOT EXISTS worker_inbox_event (
  consumer_name VARCHAR(128) NOT NULL COMMENT '稳定的消费者名称',
  event_id CHAR(36) NOT NULL COMMENT '事件唯一 ID',
  event_type VARCHAR(128) NOT NULL COMMENT '事件类型',
  schema_version SMALLINT UNSIGNED NOT NULL COMMENT '事件契约版本',
  aggregate_id CHAR(36) NOT NULL COMMENT '事件聚合 ID',
  aggregate_revision BIGINT UNSIGNED NOT NULL COMMENT '事件聚合版本',
  trace_id VARCHAR(128) NOT NULL COMMENT '请求追踪 ID',
  occurred_at DATETIME(6) NOT NULL COMMENT '事件发生时间，按 UTC 保存',
  payload_sha256 CHAR(64) NOT NULL COMMENT '事件 payload 摘要',
  received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT 'Worker 接收时间',
  PRIMARY KEY (consumer_name, event_id),
  KEY idx_worker_inbox_aggregate (aggregate_id, aggregate_revision),
  KEY idx_worker_inbox_received (received_at)
) ENGINE=InnoDB COMMENT='Worker 事件 Inbox 去重记录';
```

### 4.3 约束

- 主键使用 `(consumer_name, event_id)`，允许未来同一个事件被不同消费者分别处理。
- `aggregate_revision` 在事件 JSON 中以字符串传输，落库前校验非负十进制格式，再转换为 `BIGINT UNSIGNED`。
- `payload_sha256` 用于发现同一 `event_id` 对应不同 payload 的异常情况。
- 不添加 Server 表外键。Worker 数据库不拥有 Server 的提交和评测任务事实。

## 5. 表二：`worker_task`

### 5.1 职责

该表记录 Worker 已经接收并准备后续调度的逻辑任务。它只登记任务引用和接收状态，不保存源代码正文、凭据或完整评测日志。

### 5.2 建议结构

```sql
CREATE TABLE IF NOT EXISTS worker_task (
  worker_task_id CHAR(36) NOT NULL COMMENT 'Worker 本地任务 ID',
  evaluation_task_id CHAR(36) NOT NULL COMMENT 'Server 评测任务 ID',
  submission_id CHAR(36) NOT NULL COMMENT 'Server 提交 ID',
  language VARCHAR(16) NOT NULL COMMENT 'Server worker-fact 核验的规范语言：JAVA、CPP、PYTHON3',
  content_version CHAR(36) NOT NULL COMMENT '任务内容版本',
  batch_id CHAR(36) NULL COMMENT '批次 ID，无批次时为空',
  source_event_id CHAR(36) NOT NULL COMMENT '来源 evaluation.requested 事件 ID',
  aggregate_revision BIGINT UNSIGNED NOT NULL COMMENT '接收时的任务版本',
  status VARCHAR(32) NOT NULL COMMENT 'Worker 本地任务状态',
  available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '允许调度时间',
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '创建时间',
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
    ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '更新时间',
  version BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  PRIMARY KEY (worker_task_id),
  UNIQUE KEY uk_worker_task_evaluation_task (evaluation_task_id),
  UNIQUE KEY uk_worker_task_source_event (source_event_id),
  KEY idx_worker_task_queue (status, available_at),
  KEY idx_worker_task_submission (submission_id),
  CONSTRAINT chk_worker_task_status
    CHECK (status IN ('RECEIVED', 'QUEUED'))
) ENGINE=InnoDB COMMENT='Worker 本地评测任务接收记录';
```

### 5.3 约束

- `evaluation_task_id` 唯一，防止不同事件重复安排同一个 Server 任务。
- `source_event_id` 唯一，保证一个事件最多产生一条本地任务接收记录。
- `status` 当前只使用 `RECEIVED` 和 `QUEUED`。任务领取、执行重试和终态应在后续迁移中扩展。
- `available_at` 和 `version` 为后续原子领取预留，但当前消费阶段不实现租约逻辑。
- 不为 `submission_id`、`evaluation_task_id`、`content_version` 创建跨库外键。

## 6. 事件引用核验

消费 `evaluation.requested` 时至少核验：

- `event_type` 为 `evaluation.requested`；
- `schema_version` 为 `1`；
- `aggregate_id == payload.evaluation_task_id`；
- `aggregate_revision` 格式正确；
- `submission_id`、`evaluation_task_id`、`content_version` 格式正确；
- `batch_id` 为 UUID 或 `null`；
- Server 受控接口返回的任务事实与事件引用一致。

Worker 不直接查询 Server 数据库。需要核验任务存在性、提交关系和内容版本时，调用受控的内部任务事实接口。

## 7. 后续扩展边界

阶段 B 之后的执行数据模型已冻结在 [M0-C Worker 任务租约与执行尝试数据模型](../../../docs/m0-c/01-Worker任务租约与执行尝试数据模型.md)。`worker_task_attempt` 与 Inbox 分离；Server 是租约、fencing epoch 和执行预算的权威方，Worker 只持久化授权镜像及本地运行状态。Inbox 插入/消息投递次数不得作为执行尝试次数。

## 8. 本阶段验收条件

- Worker 能连接 `code_platform_worker`，不使用 Server 的 `coder` 账号；
- 合法事件的 Inbox 和 `worker_task` 在一个事务中提交；
- 相同 `event_id` 重复投递只产生一次本地任务；
- 事务失败时消息不会被 ACK；
- 事务提交后 ACK 前进程中断，重投后仍能通过 Inbox 幂等处理；
- Worker 数据库没有指向 Server schema 的外键；
- 当前表结构没有提前承担租约、沙箱、评分或结果回传职责。
