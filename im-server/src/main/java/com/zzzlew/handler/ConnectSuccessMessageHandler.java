package com.zzzlew.handler;

import cn.hutool.extra.spring.SpringUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.zzzlew.domain.Message;
import com.zzzlew.domain.dto.UserBaseDTO;
import com.zzzlew.domain.response.DevicePresenceResponseVO;
import com.zzzlew.domain.response.LoginSuccessResponseVO;
import com.zzzlew.publish.MQMessagePublish;
import com.zzzlew.result.MessageResult;
import com.zzzlew.utils.ChannelManageUtil;
import com.zzzlew.utils.DevicePresence;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Set;

import static com.zzzlew.constant.RedisConstant.USER_FRIEND_LIST_KEY;
import static com.zzzlew.constant.RedisConstant.USER_OFFLINE_MESSAGE_CONTENT_KEY;


/**
 * @Auther: zzzlew
 * @Date: 2025/11/19 - 11 - 19 - 15:15
 * @Description: com.zzzlew.zzzimserver.websocket
 * @version: 1.0
 */
@Slf4j
@ChannelHandler.Sharable
public class ConnectSuccessMessageHandler extends ChannelInboundHandlerAdapter {

    // private RedissonClient redissonClient;
    private StringRedisTemplate stringRedisTemplate;
    private MQMessagePublish mqMessagePublish;

    // 需要手动注入 StringRedisTemplate，不能使用 @Autowired 注解，因为 NettyWebSocketServerHandler 是手动创建的，
    // 而不是由 Spring 管理的，并且 handler不能注入到spring 容器中，所以需要手动注入 StringRedisTemplate
    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        if (this.stringRedisTemplate == null) {
            // this.redissonClient = SpringUtil.getBean(RedissonClient.class);
            this.stringRedisTemplate = SpringUtil.getBean(StringRedisTemplate.class);
            this.mqMessagePublish = SpringUtil.getBean(MQMessagePublish.class);
        }
    }

    /**
     * 通道就绪后调用，一般用来初始化
     *
     * @param ctx 通道处理器上下文（包含当前Channel信息）
     */
    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        log.info("与客户端 {} 建立连接，通道开启！", ctx.channel().remoteAddress());
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
        if (evt instanceof WebSocketServerProtocolHandler.HandshakeComplete) {
            log.info("ws协议正式搭建完成，通道成功开启，客户端 {} 握手完成！", ctx.channel().remoteAddress());
            // 在Http请求校验token时就将用户信息存储上下文中了
            UserBaseDTO userInfo = ChannelManageUtil.getUser(ctx.channel());
            if (userInfo == null) {
                log.info("用户信息上下文丢失");
                ctx.close();
                return;
            }
            Long userId = userInfo.getId();
            // 确认凭据仍有效。如果 Access Token 已失效或被同端新登录替换，拒绝登记。
            // 登记连接。记录该用户的 desktop 或 app 连接在哪个 Netty 节点，并写入在线状态和连接存活标记。同端重连会覆盖原来的路由。
            // 返回 1 表示此前没有设备路由，0 表示已有路由。两种情况都补推离线消息，只有 1 会通知好友上线。
            Long first = DevicePresence.register(stringRedisTemplate, userId, ctx.channel());
            if (first == null || first < 0) {
                ctx.close();
                return;
            }

            ChannelManageUtil.register(ctx.channel());
            // 给刚建好的连接发送该账号的设备在线快照，例如让桌面端知道同账号的 App 是否在线。
            DevicePresence.pushSnapshot(stringRedisTemplate, ctx.channel());

            // 短断线重连只走 WS 握手。旧路由可能尚未清理，已有路由时也检查 Redis 暂存。
            pushOfflineMessages(userId, ctx.channel());

            if (first == 0) {
                // 该账号此前已有设备路由，通知在线连接重新查询 Redis，让其他端也能刷新设备状态。
                mqMessagePublish.sendToCluster(MessageResult.single(new DevicePresenceResponseVO(), userId));
                return;
            }

            String key = USER_FRIEND_LIST_KEY + userId;
            // 1 从redis中获取当前用户的好友列表id
            List<Long> friendIds = stringRedisTemplate.opsForSet().members(key).stream().map(s -> Long.valueOf(s)).toList();

            LoginSuccessResponseVO loginSuccessResponseVO = new LoginSuccessResponseVO();
            loginSuccessResponseVO.setUserId(userId);
            loginSuccessResponseVO.setAvatar(userInfo.getAvatar());
            loginSuccessResponseVO.setName(userInfo.getUsername());

            // 给好友发送自己上线的消息
            // RTopic topic = redissonClient.getTopic(SYSTEM_MESSAGE_BROADCAST);
            MessageResult result = MessageResult.multiple(loginSuccessResponseVO, friendIds);
            // topic.publish(result);
            mqMessagePublish.sendToCluster(result);

        }
    }

    /**
     * 推送离线消息给用户
     */
    public void pushOfflineMessages(Long userId, Channel channel) {
        String offlineMessageKey = USER_OFFLINE_MESSAGE_CONTENT_KEY + userId;

        var offlineMessages = stringRedisTemplate.opsForZSet();
        Set<String> messageJsonSet = offlineMessages.range(offlineMessageKey, 0, -1);

        if (messageJsonSet == null || messageJsonSet.isEmpty()) {
            return;
        }

        for (String messageJson : messageJsonSet) {
            // 检查 Channel 是否活跃
            if (!channel.isActive()) {
                log.warn("用户 {} 的 Channel 已断开，停止推送离线消息", userId);
                break;
            }

            try {
                Message message = parse(messageJson);
                // 每次写成功后只移除对应消息。再次断线时，未写出的消息在原 TTL 内仍可补推。
                channel.writeAndFlush(message).addListener(future -> {
                    if (!future.isSuccess()) return;
                    try {
                        offlineMessages.remove(offlineMessageKey, messageJson);
                    } catch (RuntimeException e) {
                        log.warn("移除已推送的离线消息失败，用户 {}", userId, e);
                    }
                });
            } catch (Exception e) {
                log.error("推送离线消息失败，messageJson: {}", messageJson, e);
            }
        }
    }

    public Message parse(String json) {
        // 先解析成 JSONObject
        JSONObject jsonObject = JSON.parseObject(json);
        // 拿到 messageType
        int messageType = jsonObject.getIntValue("messageType");
        // 用已有的 messageClasses Map 拿到对应的 Class
        Class<? extends Message> clazz = Message.getMessageClass(messageType);
        if (clazz == null) {
            throw new RuntimeException("未知的 messageType: " + messageType);
        }
        // 4. 转换成对应的子类
        return jsonObject.toJavaObject(clazz);
    }
}
