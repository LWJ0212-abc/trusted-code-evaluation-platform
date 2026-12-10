# Worker 三类认证验证方案

## 1. 文档目的

本文定义 Worker 接入评测消费链路时的三类认证验证方案：

1. Worker 调用 Server 内部任务事实接口的 OAuth2 服务认证；
2. Worker 连接 RabbitMQ 的 Broker 凭据认证；
3. Worker 连接独立 Worker 数据库的数据库凭据认证。

这三类认证分别保护不同边界，不能互相替代：

| 认证链路 | 保护对象 | 认证结果表示什么 |
| --- | --- | --- |
| Worker -> Server | 内部 HTTP API | Worker 具备读取指定任务事实的服务权限 |
| Worker -> RabbitMQ | 消息代理连接和虚拟主机 | Worker 具备消费指定消息拓扑的权限 |
| Worker -> Worker DB | 本地持久化存储 | Worker 具备读写自己的 Inbox 和任务事实的权限 |

认证通过不代表业务操作一定成功。事件格式、任务引用、revision、Inbox 幂等和事务提交仍需单独验证。

## 2. 范围与非目标

### 2.1 本文范围

- 验证 Worker 是否使用独立服务身份访问 Server；
- 验证 Server 是否校验 Worker token 的签名、issuer、有效期和 scope；
- 验证 RabbitMQ 用户、密码、virtual host 和最小权限；
- 验证 Worker 使用独立数据库账号和 schema；
- 验证认证失败时的启动、请求、消费和重试行为；
- 定义单元测试、组件测试和集成测试的验收证据。

### 2.2 当前代码基线

以下是检查本文对应配置时观察到的代码状态，不等于全部验收已通过：

| 能力 | 当前代码状态 |
| --- | --- |
| Worker Client Credentials | 已配置 `worker-service`、`client_credentials` 和 `evaluation.task.read`；使用 Spring OAuth2 Client 管理授权客户端 |
| Worker HTTP Bearer 注入 | `RestClient` 已配置 OAuth2 请求拦截器 |
| Server JWT Resource Server | 已启用 JWT Resource Server，并从配置的 issuer URI 加载验证元数据 |
| Server 内部接口 scope | `/internal/v1/evaluation-tasks/**` 已要求 `SCOPE_evaluation.task.read` |
| Server audience 校验 | 当前配置中未见显式 audience validator；若架构要求 audience 隔离，需要补充实现和拒绝测试 |
| RabbitMQ 账号 | Worker 通过环境变量读取用户名、密码和 virtual host |
| RabbitMQ TLS | 当前 Worker YAML 未见 TLS trust-store/证书配置；生产 TLS 需按部署配置验证 |
| Worker 数据库边界 | Worker 配置独立的 `code_platform_worker` schema 和独立账号变量；需通过实际数据库权限测试证明隔离 |

因此本文将 audience 和 TLS 作为部署/实现验收条件，不宣称它们已由当前配置保证。

### 2.3 不在本文范围

- 用户浏览器登录和平台会话 Cookie；
- Worker 任务事实之外的业务授权规则；
- 用户代码沙箱、租约、执行尝试和结果回传；
- RabbitMQ 消息内容契约和 Inbox 幂等本身；
- 生产环境密钥管理产品的具体选型。

## 3. 总体认证边界

```text
                         +------------------+
                         |     Keycloak     |
                         | token endpoint   |
                         +---------+--------+
                                   |
                    client_credentials
                                   |
                                   v
+---------+       Bearer token   +--+---------+
| Worker  +--------------------->+   Server   |
|         |                      | Resource   |
|         |                      |  Server    |
+----+----+                      +------------+
     |                                   ^
     | AMQP username/password             |
     v                                   |
+----+-----------+                       |
|   RabbitMQ     |                       |
| vhost / queue  |                       |
+----------------+                       |

     |
     | Worker DB username/password
     v
+----+----------------+
| code_platform_worker |
| Inbox / worker_task  |
+----------------------+
```

Worker 必须同时满足以下条件才能完成一次合法事件接收：

1. 已通过 RabbitMQ 连接认证并收到消息；
2. 已通过 OAuth2 服务身份认证并能读取 Server 任务事实；
3. 已通过 Worker 数据库认证并能提交 Inbox/task 本地事务。

任一条件失败，都不能在未持久化本地接收事实的情况下 ACK 消息。

## 4. Server HTTP 服务认证

### 4.1 认证方案

采用 OAuth2 Client Credentials：

```text
Worker
  -> Keycloak token endpoint
  -> client_id + client_secret
  -> access_token
  -> Server /internal/v1/evaluation-tasks/{id}/worker-fact
```

Worker 不使用用户登录 Cookie，不模拟浏览器登录，也不把 `trace_id`、`event_id` 或 RabbitMQ 用户名当作 HTTP 授权凭证。

当前注册应保持以下语义：

| 配置项 | 约束 |
| --- | --- |
| registration id | `worker-service` |
| grant type | `client_credentials` |
| scope | `evaluation.task.read` |
| token endpoint | Keycloak 当前 realm 的 token endpoint |
| client secret | 仅由外部环境或密钥管理系统注入 |
| HTTP client | Spring OAuth2 Client 管理 token 获取、缓存和续期 |

### 4.2 Server 端校验

Server 作为 OAuth2 Resource Server 处理 Worker 请求。对 `/internal/v1/evaluation-tasks/**` 至少执行：

1. 读取 Bearer token；
2. 根据 issuer 元数据或配置的公钥校验签名；
3. 校验 `iss` 与配置的 Keycloak realm 一致；
4. 校验 token 未过期，必要时校验 `nbf`；
5. 将 scope 映射为 `SCOPE_evaluation.task.read`；
6. 只有具备该 authority 的请求才能访问内部任务事实接口。

如果部署要求按服务受众隔离，还必须校验 `aud` 包含 Server API 的受众值。仅校验 token 来自 Keycloak 不能证明 token 是发给 Server 的。

### 4.3 成功请求验证

使用有效的 `worker-service` client 配置：

1. Worker 向 Keycloak 请求 token；
2. token 含正确 issuer、有效期和 `evaluation.task.read` scope；
3. Worker 的 `RestClient` 自动附加 `Authorization: Bearer ...`；
4. Server 返回 HTTP 200 和任务事实；
5. Worker 才能继续进行任务引用比较。

测试应验证返回事实中的 task ID、submission ID、content version、revision 和 `worker_receivable`，因为认证通过不等于任务可以接收。

### 4.4 失败场景和处理

| 场景 | Server 结果 | Worker 处理 | 是否 ACK |
| --- | --- | --- | --- |
| 无 Authorization header | 401 | 记录认证失败，不能继续消费 | 否 |
| token 签名错误 | 401 | 不重试同一个坏 token，进入认证故障路径 | 否 |
| issuer 错误 | 401 | 视为部署配置错误并告警 | 否 |
| token 过期 | 401 | 清除旧授权，重新获取 token，最多重试一次 | 否，除非后续成功 |
| 缺少 `evaluation.task.read` | 403 | 告警并停止无界重试 | 否 |
| audience 不属于 Server | 401/403 | 视为 token 配置错误 | 否 |
| Server 连接失败或超时 | 无 HTTP 响应 | 有界延迟重试 | 否 |
| Server 返回 5xx | 5xx | 有界延迟重试 | 否 |

认证失败不能被转换成“任务不存在”，也不能因为消息格式正确就 ACK。

### 4.5 Token 生命周期验证

验证以下行为：

- 首次请求能够自动获得 token；
- 同一服务身份在有效期内复用缓存 token；
- token 即将过期或已过期时能够重新获取；
- 401 后只重新获取并重试一次；
- 连续 401 不形成无限刷新循环；
- 日志中不打印 client secret、完整 access token 或 Authorization header；
- 多个消费线程不会为同一服务身份产生无界并发刷新。

### 4.6 推荐测试 seam

**HTTP 调用 seam**：Worker 的任务事实客户端。用测试 HTTP Server 返回 200、401、403、404、5xx 和超时，观察 Worker 的结果分类与是否允许继续消费。

**Server 安全 seam**：Server 的 HTTP 入口。使用真实 JWT 或受控测试 token，验证正确 scope 可以访问、缺失/错误 scope 被拒绝、普通用户会话不能访问内部接口。

**Token 管理 seam**：OAuth2 授权客户端管理器与 Keycloak token endpoint。验证获取、缓存、过期刷新和一次性 401 重试，不测试 Spring 私有实现细节。

## 5. RabbitMQ Broker 认证

### 5.1 认证方案

Worker 使用 RabbitMQ 用户名、密码和 virtual host 建立 AMQP 连接：

```yaml
spring.rabbitmq.addresses: ${RABBITMQ_ADDRESSES}
spring.rabbitmq.username: ${RABBITMQ_USERNAME}
spring.rabbitmq.password: ${RABBITMQ_PASSWORD}
spring.rabbitmq.virtual-host: ${RABBITMQ_VHOST:/evaluation}
```

RabbitMQ 认证和 Server OAuth2 认证是两套独立凭据。RabbitMQ 连接成功只表示 Worker 可以使用指定 Broker 资源，不表示 Worker 有权访问 Server HTTP API。

### 5.2 RabbitMQ 权限边界

Worker 账号应使用最小权限：

- 只能登录指定 virtual host；
- 只能读取 `evaluation.requested.v1` 队列；
- 只能使用该队列所需的 exchange 和 binding；
- 不授予 RabbitMQ 管理插件权限；
- 不授予其他业务队列的读取权限；
- 生产环境优先使用 TLS 连接，并验证服务端证书。

如果 Worker 只消费事件，不应授予发布权限。若后续 Worker 发布 `result.accepted`，应单独评估发布权限和 routing key，不能因为消费账号已存在就开放整个 exchange。

### 5.3 成功连接验证

1. 使用正确的 Broker 地址、用户名、密码和 virtual host 启动 Worker；
2. Worker 建立 AMQP connection 和 channel；
3. Worker 能声明或使用已存在的消费拓扑；
4. Worker 能从目标队列收到消息；
5. 事件处理仍遵循“本地事务提交后手动 ACK”，Broker 认证成功不能提前 ACK。

### 5.4 失败场景和处理

| 场景 | 预期结果 | Worker 行为 |
| --- | --- | --- |
| 用户名错误 | connection refused/认证失败 | 启动失败或进入受控重连，不消费消息 |
| 密码错误 | connection refused/认证失败 | 不进入业务处理，不 ACK |
| virtual host 错误 | connection refused | 报告部署配置错误 |
| 无 queue read 权限 | channel/consume 被拒绝 | 报告权限错误，不无限重连 |
| exchange/binding 不存在 | 消费拓扑失败或无消息 | 报告拓扑配置错误 |
| TLS 证书不可信 | TLS 握手失败 | 拒绝连接，不关闭证书校验 |
| Broker 暂时不可用 | 连接中断 | 使用有界退避重连 |

不能通过把消息设置为 auto-ack 来绕过 Broker 故障，也不能在连接失败时把事件标记为已接收。

### 5.5 推荐测试 seam

**Broker 连接 seam**：使用真实隔离 RabbitMQ 或 Testcontainers，验证凭据、virtual host、权限和 TLS 配置。

**Listener seam**：向目标队列投递测试事件，观察合法事件在事务成功后 ACK，数据库失败或 Server 暂时故障时保持未确认/可重投。

**权限 seam**：使用错误账号、错误 virtual host、无读权限账号分别连接，验证失败类型和告警信息，不测试 RabbitMQ 客户端内部类。

## 6. Worker 数据库认证

### 6.1 认证方案

Worker 使用独立数据库账号连接 `code_platform_worker`：

```yaml
spring.datasource.url: jdbc:mysql://<host>:<port>/code_platform_worker
spring.datasource.username: ${WORKER_DB_USERNAME}
spring.datasource.password: ${WORKER_DB_PASSWORD}
```

Worker 不使用 Server 的 `coder` 账号，不连接 Server 的 `code_platform` schema，也不依赖跨库外键。

### 6.2 数据库权限边界

Worker 账号至少需要本阶段 Inbox/task 所需的权限：

- `worker_inbox_event`：插入和按唯一键查询；
- `worker_task`：插入、查询和后续状态更新；
- 事务提交与回滚；
- 必要的 schema migration 权限应与运行时账号分离。

生产环境不建议给运行时账号授予任意建表、删表或管理权限。迁移账号和应用运行账号应分开。

### 6.3 成功连接验证

1. 使用 Worker 数据库凭据启动应用；
2. 连接目标 schema `code_platform_worker`；
3. 读取或写入 Worker 自有表；
4. 事务可以同时写入 Inbox 和 worker task；
5. 查询不到 Server schema 的表，也不能修改 Server 业务事实。

### 6.4 失败场景和处理

| 场景 | 预期结果 | Worker 行为 |
| --- | --- | --- |
| 用户名错误 | 数据源连接失败 | 不消费或不 ACK消息 |
| 密码错误 | 数据源连接失败 | 报告配置错误 |
| schema 错误 | 连接到错误库或初始化失败 | 启动检查必须拒绝错误边界 |
| 账号无 Inbox/task 权限 | 事务失败 | 不 ACK，按基础设施故障处理 |
| 数据库暂时不可用 | 连接/事务失败 | 不 ACK，有限重试 |
| 连接 Server schema | 边界检查失败 | 不允许作为正常配置启动 |

数据库失败不能只记录日志后 ACK，因为消息可能永久丢失。

### 6.5 事务认证验证

验证以下故障窗口：

1. Inbox 插入失败：worker task 不应产生；不 ACK；
2. worker task 插入失败：Inbox 插入必须回滚；不 ACK；
3. 两表事务提交成功：随后才 ACK；
4. 事务提交后、ACK 前进程中断：消息重投后通过 Inbox 唯一键幂等处理；
5. 不同 event ID 指向同一 evaluation task：数据库唯一约束阻止重复本地任务。

### 6.6 推荐测试 seam

**数据源 seam**：使用真实隔离 MySQL 验证用户名、密码、schema 和权限。

**本地接收事务 seam**：通过公开消费入口提交合法事件，查询 Worker 对外可观察的 Inbox/task 事实和 ACK 结果；不直接测试 repository 私有方法。

**边界 seam**：使用错误 schema 或 Server 数据库账号启动测试配置，验证应用不会把错误数据库当作 Worker 数据库正常运行。

## 7. 三类认证的联合验证

单独验证三条链路还不够，必须验证它们在一次事件消费中的组合行为。

### 7.1 正常路径

Given：

- RabbitMQ 凭据有效；
- Worker OAuth2 client credentials 有效；
- token 包含 `evaluation.task.read`；
- Server 任务存在且 `worker_receivable=true`；
- Worker 数据库可写。

When：Worker 收到合法 `evaluation.requested`。

Then：

- Worker 成功读取 Server 任务事实；
- Inbox 与 worker task 在同一个本地事务中提交；
- RabbitMQ 消息被 ACK；
- 不创建第二个 Server submission 或 evaluation task。

### 7.2 各认证链路失败

| 失败点 | Server 是否被调用 | 本地事务 | ACK |
| --- | --- | --- | --- |
| RabbitMQ 认证失败 | 否 | 无 | 无 |
| OAuth2 token 获取失败 | 否/无法完成调用 | 无 | 否 |
| Server 返回 401/403 | 已调用 | 无 | 否 |
| Server 暂时不可用 | 已调用或连接失败 | 无 | 否 |
| Worker DB 认证失败 | 可能已调用 Server | 无法提交 | 否 |
| Worker DB 事务失败 | 已完成 Server 核验 | 回滚 | 否 |
| 三者均成功 | 已调用 Server | 提交 Inbox/task | 是 |

### 7.3 验收矩阵

| 验收编号 | 场景 | 关键断言 |
| --- | --- | --- |
| AUTH-HTTP-001 | 正确 Worker token 访问任务事实 | HTTP 200，返回权威事实 |
| AUTH-HTTP-002 | 无 token | HTTP 401，不产生业务副作用 |
| AUTH-HTTP-003 | 错 issuer/签名/过期 token | 请求被拒绝 |
| AUTH-HTTP-004 | 缺少 scope | HTTP 403 |
| AUTH-HTTP-005 | token 过期 | 重新获取一次后可恢复，不能无限刷新 |
| AUTH-MQ-001 | 正确 RabbitMQ 凭据 | 能连接目标 vhost 并消费目标队列 |
| AUTH-MQ-002 | 错误凭据或 vhost | 连接失败，不进入业务消费 |
| AUTH-MQ-003 | 无队列读取权限 | 消费被拒绝并告警 |
| AUTH-DB-001 | 正确 Worker DB 凭据 | 连接 `code_platform_worker` 并提交本地事务 |
| AUTH-DB-002 | 错误凭据或 schema | 启动/连接失败，不 ACK |
| AUTH-DB-003 | 本地事务失败 | 回滚 Inbox/task，不 ACK |
| AUTH-E2E-001 | 三条认证链路均成功 | Inbox/task 提交后 ACK |
| AUTH-E2E-002 | 任一链路失败 | 无未提交事实被 ACK |

## 8. 测试层次与证据

### 8.1 单元测试

适合验证：

- token 请求配置使用 `client_credentials`；
- scope 名称和 registration ID 正确；
- HTTP 错误映射为认证失败、权限失败或暂时故障；
- token 401 只触发一次重新获取；
- 日志事件不包含 secret/token。

不应在单元测试中 mock Worker 自己的所有内部类，也不应把 Spring Security 私有实现作为测试目标。

### 8.2 组件测试

使用测试 HTTP Server、真实 Spring Security 配置和隔离数据库，验证：

- Worker RestClient 自动携带 Bearer token；
- Server Resource Server 拒绝错误 token；
- Server endpoint scope 保护生效；
- Worker 数据库事务和认证边界生效。

### 8.3 集成测试

使用隔离的 Keycloak、RabbitMQ 和 MySQL，验证完整链路：

```text
Keycloak token
  -> Worker RestClient
  -> Server internal API
  -> RabbitMQ message
  -> Worker local transaction
  -> manual ACK
```

集成测试必须记录：

- 使用的 realm/client/scope；
- RabbitMQ virtual host、queue 和权限；
- Worker 数据库 schema 和账号边界；
- HTTP 状态码、消息 ACK 状态和数据库最终事实；
- token、密码和连接字符串已脱敏。

## 9. 验收完成定义

只有以下条件全部满足，才能认为 Worker 三类认证验证完成：

- Worker 使用独立 OAuth2 client credentials 调用 Server；
- Server 校验 issuer、签名、有效期和 `evaluation.task.read` scope；
- 若启用 audience 约束，错误 audience 被拒绝；
- token 过期可有限次恢复，不能无限刷新；
- RabbitMQ 使用独立最小权限账号和正确 virtual host；
- RabbitMQ 错误凭据、错误 vhost、无队列权限均被拒绝；
- Worker 使用独立数据库 schema 和运行时账号；
- Worker 不依赖 Server 数据库或跨库外键；
- 数据库连接或事务失败时消息不会 ACK；
- 三条认证链路全部成功后，Inbox/task 事务提交并 ACK；
- 所有测试证据不包含明文 secret、密码或完整 token。

