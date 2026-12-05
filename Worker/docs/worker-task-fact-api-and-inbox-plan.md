# Worker 任务事实接口与 Inbox 开发计划

## 1. 文档目的

本文汇总 Server 与 Worker 任务事实查询接口的讨论结论，并给出完成 `evaluation.requested` Worker 接收闭环的实施顺序。本阶段只完成可靠接收和 Worker 本地任务登记，不执行用户代码、不评分、不发布 `result.accepted`。

本文与以下设计保持一致：

- `Server/docs/事件契约.json`
- `Server/docs/提交评测事件契约开发指南.md`
- `Server/docs/m0-b/02-M0-B阶段进度与后续计划.md`
- `Server/docs/后续开发步骤与实施计划.md`
- `Worker/docs/worker-database-design.md`
- `Worker/docs/worker-development-roadmap.md`

## 2. 讨论结论

### 2.1 已确认

| 项目 | 结论 |
| --- | --- |
| Worker 到 Server 的身份验证 | 必须独立验证 Worker 服务身份，不复用用户登录 Cookie，也不使用 `trace_id` 授权。 |
| 查询接口 | 同意只读接口 `GET /internal/v1/evaluation-tasks/{evaluationTaskId}/worker-fact`。 |
| 成功响应 | 使用项目现有 `ApiResponse` 包装，返回 Server 权威任务事实和 `worker_receivable`。 |
| 初次接收条件 | 任务必须存在、引用一致、事件 revision 与 Server 当前 revision 相同，且任务状态为 `PENDING`。 |
| 不一致处理 | 任务不存在、引用不符、revision 不同或状态不可接收，均不登记 Worker 任务，作为不可恢复消息隔离到 DLQ 并告警。 |
| 暂时性故障 | Server 暂时不可用时 Worker 不 ACK，按有界重试处理。 |
| 令牌续期 | 若采用 OAuth2 Client Credentials，令牌获取、缓存和过期续期优先交给 Spring OAuth2 Client 管理，不手写 JWT 过期解析和续期循环。 |

### 2.2 尚待确认或实现前核实

1. **服务认证的具体方式尚未最终确认。**OAuth2 Client Credentials 是当前推荐方案，不代表已经决定采用。项目已有 Keycloak/OIDC issuer 配置，但目前只有用户登录配置；Worker 客户端、Server JWT Resource Server 校验和权限 scope 都需要另行配置。
2. 如果采用 OAuth2 Client Credentials，需要确认 Keycloak 的 access token 含有 Server 校验所需的 `iss`、`aud` 和任务读取权限；不能只验证令牌来自 Keycloak。
3. 事件 payload 有可空 `batch_id`。实现前核对 Server 是否保存权威 batch 事实；只有 Server 能提供该事实时，才把它纳入权威引用比较。
4. Worker 当前工作区已有若干未跟踪的 DTO、实体和测试文件。实现前先检查并在其基础上继续，不要重复创建或覆盖用户已有文件。
5. Worker 当前依赖和实体表现出 MyBatis-Plus 使用痕迹，而路线图建议以 `JdbcTemplate` 实现两张表的显式 SQL。实现前需选定一种持久化方式并保持一致。

## 3. 接口契约草案

### 3.1 请求

```http
GET /internal/v1/evaluation-tasks/{evaluationTaskId}/worker-fact
Authorization: Bearer <worker-service-access-token>
Accept: application/json
```

路径中的任务 ID 必须是 UUID。该接口只用于 Worker 接收事件时核对 Server 权威任务事实，不返回源码正文、对象存储凭据、长期签名 URL 或完整日志。

### 3.2 成功响应

```json
{
  "code": "SUCCESS",
  "message": "请求成功",
  "data": {
    "evaluation_task_id": "00000000-0000-4000-8000-000000000001",
    "submission_id": "00000000-0000-4000-8000-000000000002",
    "content_version": "00000000-0000-4000-8000-000000000003",
    "revision": "0",
    "status": "PENDING",
    "worker_receivable": true
  },
  "trace_id": "trace-example",
  "timestamp": "2026-12-03T00:00:00Z",
  "retryable": false
}
```

`revision` 使用十进制字符串，避免 bigint 经 JSON 数字或 JavaScript number 传输时精度丢失。Worker 必须逐项比较事件引用与响应事实，并自行比较 `aggregate_revision`。

### 3.3 HTTP 与消费处理

| 情况 | Server 响应/Worker 处理 |
| --- | --- |
| 任务存在且事实可返回 | HTTP 200；Worker 比较事件与响应。所有引用、revision 一致且 `worker_receivable=true` 后才进入本地事务。 |
| 任务不存在 | HTTP 404；Worker 不写 Inbox/task，拒绝并进入 DLQ。 |
| 无令牌或令牌无效 | HTTP 401；Worker 可刷新令牌并重试一次；仍失败则不 ACK，记录认证故障并停止热循环。 |
| 身份有效但权限不足 | HTTP 403；视为部署/权限配置错误，告警，不无限重试。 |
| 任务事实不允许接收 | HTTP 200，返回当前事实和 `worker_receivable=false`；Worker 不写任务，隔离到 DLQ。 |
| Server 暂时不可用或超时 | HTTP 5xx/连接失败；Worker 不 ACK，按有界延迟重试策略恢复。 |

任务存在但提交 ID、内容版本或 revision 不一致，由 Worker 对照 HTTP 200 返回事实后判定为不可恢复引用冲突并隔离。任务 ID 不存在由 Server 返回 404。这样错误语义清晰，且 Worker 不需要向 Server 传入事件中的所有字段来换取一个布尔值。

## 4. 推荐认证方案及边界

### 4.1 推荐方案：OAuth2 Client Credentials

若确认采用 OAuth2 Client Credentials：

1. 在 Keycloak 中为 Worker 建立独立 confidential client，启用 service account/client credentials。
2. 仅授予调用任务事实接口所需的权限，例如 `evaluation.task.read`；Worker 不使用管理员或用户角色。
3. Worker 使用 client ID 和密钥从 Keycloak token endpoint 获取 access token。
4. Worker 通过 Spring OAuth2 Client 管理 access token 缓存及过期后的重新获取，不在代码中硬编码令牌。
5. Server 增加 JWT Resource Server 校验，至少检查签名、issuer、有效期、audience 和所需权限。
6. client secret 通过环境变量或密钥管理系统注入；日志、异常信息和诊断输出不得包含 secret 或完整 token。
7. 令牌响应中的 `expires_in` 由 OAuth2 客户端管理。若自定义令牌缓存，必须设置过期提前量并处理并发刷新；优先不自建该缓存。
8. 接口返回 401 时允许清除旧授权并重新获取 token 后重试一次；重复 401 作为认证配置问题处理，不能无限循环。

JWT access token 通常由 Server 使用缓存的签名公钥本地验证，不会每次业务请求都访问 Keycloak。只有获取/更新 token 时 Worker 才请求 Keycloak；每次接口请求仍携带当前有效 token。

主要代价是 Keycloak 客户端、Server Resource Server 和权限映射的配置与测试工作。client secret 仍是长期敏感凭据，令牌泄露也可在其有效期内被重放；需要 TLS、短有效期、最小权限和安全注入。若使用 Keycloak，必须验证 access token 的 audience 配置确实指向 Server API。

静态共享 Bearer Token 可作为受限的本地开发备选，但有效期、轮换、审计和细粒度授权能力较弱。除非单独决定，不把它当作生产认证方案，也不将两种方案悄悄混用。

## 5. 详细开发步骤

### 阶段 0：补齐基线证据并检查现有改动

1. 在 Worker 数据库执行 `SHOW CREATE TABLE worker_inbox_event` 和 `SHOW CREATE TABLE worker_task`，保存输出或字段/索引核对记录。
2. 核对 Worker 连接 `code_platform_worker`，不使用 Server 的 `code_platform` 业务表或 `coder` 账号。
3. 核对 RabbitMQ vhost、主队列、routing key、DLX 和 DLQ 与 Server 配置一致。
4. 检查 Worker 当前未跟踪源文件、依赖和已有测试，确认 DTO、Entity、RabbitMQ 配置可复用的部分。
5. 决定本阶段采用 `JdbcTemplate` 显式 SQL，还是沿用 MyBatis-Plus；不得两种方式重复实现同一 Repository。

**验收：**表结构核对记录完成；Worker 数据库边界和消息拓扑清楚；确认后续改动不会覆盖用户已有未跟踪文件。

### 阶段 1：冻结并实现 Server 任务事实接口

1. 将第 3 节请求、响应、状态码和消费语义作为接口契约；确认 batch 权威事实是否可查询。
2. 在 Server submission/evaluation 查询边界增加按 `evaluationTaskId` 查询任务事实的 Repository 能力；当前 Repository 只有保存操作，需增加只读查询实现。
3. 增加内部 API Controller 和响应 DTO，返回任务 ID、提交 ID、内容版本、revision、状态和 `worker_receivable`。
4. 只允许任务状态 `PENDING` 返回 `worker_receivable=true`；其他状态仍返回当前事实，但标记不可接收。
5. 实现 404 和统一错误响应；不把数据库异常映射成 404。
6. 对接口增加测试：存在任务、任务不存在、`PENDING`、各非接收状态、revision 大整数序列化为字符串、响应不泄漏源码和凭据。

**验收：**Server 接口契约测试通过，任何状态判定都来自持久化任务事实；接口不读写 Worker 数据库。

### 阶段 2：确定并接入服务认证

1. 用户确认 OAuth2 Client Credentials 或其他单独服务认证方式；未确认前不把推荐方案写成既定事实。
2. 若采用 OAuth2 Client Credentials，建立独立 Worker service client 和最小权限 scope/role，确认 access token 的 `iss`、`aud`、过期时间和权限 claim。
3. Server 配置 Resource Server JWT 验证，并限制该身份只访问内部任务事实查询接口。
4. Worker 配置 OAuth2 Client 和调用端授权管理，client secret 由外部配置注入；不实现自定义 JWT parser 或无界 token refresh loop。
5. 添加安全测试：缺失/无效/过期 token 返回 401；有效但权限不足返回 403；有正确权限的 Worker 可读取事实；普通用户不能借服务接口越权。
6. 验证令牌到期刷新；验证 401 后只重新获取并重试一次。

**验收：**Worker 与用户身份分离；token 更新由所选机制可靠处理；Server 对 issuer、audience 和权限进行校验；凭据不会进入仓库或日志。

### 阶段 3：实现 Worker 事件契约校验

1. 先审查现有 `EvaluationRequestedEvent` / payload 文件；若字段和命名匹配则补齐，不创建重复 DTO。
2. 把权威 `Server/docs/事件契约.json` 及合法 fixture 纳入 Worker 可版本化测试资源，明确从 Server 文档同步的流程。
3. 运行时先校验完整原始 JSON Schema，再反序列化；Jackson 反序列化成功不等于契约有效。
4. 校验 `event_type=evaluation.requested`、`schema_version=1`、必填 envelope/payload 字段、UUID、UTC `Z` 时间、revision 十进制字符串、batch UUID/null，以及 `additionalProperties=false`。
5. 校验 `aggregate_id == payload.evaluation_task_id`。
6. 对规范化 payload 计算 SHA-256，供 Inbox 内容冲突诊断使用。
7. 增加测试：合法 fixture、缺字段、额外字段、错误 UUID、非法/负数 revision、非 UTC-Z 时间、未知版本、payload SHA-256 稳定。

**验收：**契约错误在访问 Server 接口和写库之前被拒绝；未知字段和未知 schema 版本不会产生业务副作用。

### 阶段 4：实现 Server 事实核验客户端和接收用例

1. 定义 Worker `ServerTaskFactClient` 端口和 HTTP 适配器，配置连接/读取超时。
2. 在 Rabbit Listener 线程中先完成 Schema 校验，再调用 Server 查询；此时尚未开启 Worker 数据库事务。
3. 比较响应的 task ID、submission ID、content version、revision 和状态；revision 使用十进制整数语义比较，不使用浮点数。
4. 只有事实完全匹配且 `worker_receivable=true` 才进入 Inbox/Worker task 本地事务。
5. 404、引用不匹配、revision 不同或不可接收状态归为永久错误，走隔离/DLQ；超时、连接失败和 5xx 归为暂时错误，不 ACK 并有界重试。
6. 若启用 OAuth2，令牌获取/刷新失败不得转成永久消息格式错误。

**验收：**Server 不可用不会留下半成品 Inbox/task；永久业务冲突与暂时基础设施故障有不同处理路径。

### 阶段 5：实现 Inbox 与 Worker task 本地事务

1. 审查现有 Inbox/Worker task Entity；匹配设计文档后复用，不覆盖现有字段或工作区更改。
2. 用选定的持久化技术实现 Repository：Inbox 按 `(consumer_name, event_id)` 唯一键登记，Worker task 按 `evaluation_task_id` 和 `source_event_id` 唯一键登记。
3. 在一个 Worker 本地事务中写 Inbox 和 Worker task；使用数据库唯一约束作为并发幂等的最终保障。
4. Inbox 首次插入成功后创建本地任务记录，初始状态限于设计文档规定的 `RECEIVED`/`QUEUED`；本阶段不增加执行状态、租约或尝试表。
5. 同一 event ID 且 payload 摘要相同：按重复事件幂等 ACK，不重复创建 task。
6. 同一 event ID 但摘要不同：作为冲突消息隔离并告警，不覆盖原 Inbox 内容。
7. 不同 event ID 指向相同 evaluation task：读取现有 task 核验引用，不允许无条件覆盖或新增第二个逻辑任务。
8. 测试 Inbox 写入成功但 task 写入失败时整个事务回滚；测试唯一键并发冲突只产生一次任务记录。

**验收：**Inbox 与 Worker task 原子提交；Worker 不连接或写入 Server 业务表；任何失败不会留下不一致的本地事实。

### 阶段 6：实现 RabbitMQ Listener、ACK 和 DLQ 路径

1. 使用配置中的 `evaluation.requested.v1` 队列；确认 Server/Worker queue 与 routing key 一致。
2. 保持 `acknowledge-mode: manual`，Listener 显式获取并 ACK/NACK delivery。
3. 合法新消息：契约校验、Server 事实核验、本地事务提交后再 ACK。
4. 相同事件重复投递且摘要一致：确认已持久接收后 ACK。
5. 非法契约、引用冲突和不可接收状态：拒绝且不 requeue，利用 DLX 进入 DLQ；记录安全错误分类和 event/trace ID。
6. Worker 数据库失败、Server 超时/5xx、token 临时获取失败：不 ACK，使用有界延迟重试，避免立即无限 requeue 热循环。
7. 日志不得包含源码、凭据、access token 或完整敏感 payload。

**验收：**ACK 只发生在 Inbox/task 持久提交或已确认幂等重复之后；永久错误进入 DLQ，暂时错误可恢复重投。

### 阶段 7：故障与集成验收

至少验证以下场景：

1. 首次合法事件：Inbox 一条、Worker task 一条、ACK 一次。
2. 同 event ID、同 payload 重投：不增加 task，ACK。
3. 同 event ID、不同 payload：不覆盖旧事实，隔离并告警。
4. Inbox 插入后 Worker task 插入失败：事务回滚，不 ACK。
5. 数据库不可用：不 ACK，消息可重新处理。
6. 本地事务提交后、ACK 前进程中断：重投后识别为重复并 ACK。
7. Server 返回 404、引用不匹配、revision 不匹配或不可接收状态：无本地 task，消息进入 DLQ。
8. Server 超时或 5xx：不 ACK，经过有界重试可以恢复。
9. OAuth2 过期令牌：自动换新；单次 401 重新获取后重试；永久无权限报 403 并告警。
10. 并发消费者收到同一事件：唯一约束保证只有一次业务副作用。

建议分别运行：

```bash
mvn -f Server/pom.xml test
mvn -f Worker/pom.xml test
```

对需要真实 MySQL、RabbitMQ 和 Keycloak 的集成场景，使用隔离的测试配置；不要将本地占位凭据当作生产配置。

**阶段完成定义：**上述接收、幂等、ACK、DLQ 和故障恢复行为通过自动化测试或可复现演练后，才将 Worker Inbox 接收闭环标记完成。

## 6. 当前不在本阶段的工作

- Worker 租约、heartbeat、fencing token 和执行尝试模型；
- 用户代码沙箱和资源限制；
- 评分、结果持久化、Worker Outbox 与 `result.accepted`；
- Server 结果 Inbox、成绩发布和反馈投影；
- 将 Redis 用作 Inbox、幂等或任务状态事实来源。

这些工作应在 Worker Inbox 接收闭环验收通过后另行设计。
