# Aeon Java 服务端

Aeon 的服务端基于 Java 17、Spring Boot 3.2.10、Spring Cloud Gateway 和 Netty，为 [Electron 桌面端](https://github.com/1zzzlw/WeChat-Electron-vue-vite) 和 [Flutter 移动端](https://github.com/1zzzlw/https---github.com-1zzzlw-IM_App) 提供 HTTP 接口和实时消息服务。客户端截图见桌面端 README。

## 服务分工

| 模块 | 默认端口 | 职责 |
| --- | --- | --- |
| `im-gateway` | 8080 | HTTP 鉴权与服务路由 |
| `im-auth` | 8081 | 注册、登录、凭据刷新和会话管理 |
| `im-chat` | 8082 | 单聊、群聊、历史消息、文件传输和群文件版本 |
| `im-content` | 8083 | 收藏与笔记 |
| `im-social` | 8084 | 好友关系、申请和群聊社交操作 |
| `im-moments` | 8085 | 世界频道、帖子搜索与排序、评论采纳和群聊关联 |
| `im-pay` | 8086 | 钱包、账单、红包和打赏 |
| `im-server` | 8000 | Netty WebSocket 连接、在线状态、消息推送和跨节点投递 |
| `im-api`、`im-common` | — | 服务调用契约与公共代码 |

MySQL 保存业务数据，Redis 管理会话、在线状态和缓存，RabbitMQ 参与消息持久化与跨节点投递，MinIO 保存文件和媒体。Nacos 提供服务发现，Canal 监听帖子变更并处理详情缓存失效。

## 本地启动

1. 准备 JDK 17、Maven，以及 MySQL、Redis、RabbitMQ、MinIO、Nacos 和 Canal。Canal 使用 MySQL binlog，运行世界频道服务时要对齐监听库和表。
2. 在新 MySQL 库中导入 [初始化 SQL](db/zzz-im-server.sql)。已有库如果尚未升级群文件版本、帖子采纳和群聊关联等结构，执行一次 [20261228 迁移](db/20261228_community_chat.sql)。
3. 检查各模块的 `src/main/resources/application.yml` 和对应的 `application-dev.yml`。容器部署使用 `docker` profile 时，配置对应的 `application-docker.yml`。服务地址、凭据、桶名与实际环境保持一致。
4. 从仓库根目录构建。先启动需要的业务服务与 `im-server`，再启动 `im-gateway` 和客户端所用的 Nginx 入口。

```bash
mvn -B -ntp package -DskipTests
```

例如，启动鉴权服务和 HTTP 网关。

```bash
java -jar im-auth/target/im-auth.jar --spring.profiles.active=dev
java -jar im-gateway/target/im-gateway.jar --spring.profiles.active=dev
```

其余可运行模块的 JAR 位于各自的 `target/` 目录。

## 客户端入口

仓库中的 [Nginx 示例](nginx-1.28.2/conf/nginx.conf) 给出了两条入口。按实际部署修改上游地址。

| 客户端入口 | 默认转发目标 |
| --- | --- |
| HTTP `:81` | Spring Cloud Gateway `:8080` |
| WebSocket `:80/ws` | Netty 节点 `:8000`、`:8001` |

单节点部署时，上游使用实际启动的 Netty 节点。多节点部署时，为各节点设置独立的 `netty.websocket.cluster-id`，并使上游端口与各节点的 `netty.websocket.port` 对应。附件下载地址由服务端返回，MinIO 外部访问地址应能被客户端访问。

## 关键流程

- **会话与在线状态**区分桌面端和移动端。同类设备登录时，服务端通知旧连接关闭，客户端结束旧会话并返回登录页。
- **文件传输**通过分片索引确认上传进度，支持暂停续传和对已上传文件的复用。群文件版本沿用原消息关联，发送状态按消息 ID 更新。
- **频道排序**为新帖写入最新列表和热度排行榜，热度按点赞数计算。世界频道服务启动时按批补录漏入热榜的旧帖，并保留已有分数。

## 技术记录

[历史技术复盘](docs/技术复盘.md) 收录了 Netty、Redis 与 RabbitMQ 的实现记录和历史压测结果。阅读结果时请结合当时的测试环境和并发参数。
