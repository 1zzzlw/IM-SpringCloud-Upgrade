package com.zzzlew.listener;

import com.alibaba.fastjson.JSON;
import com.zzzlew.domain.Message;
import com.zzzlew.result.MessageResult;
import com.zzzlew.utils.ChannelManageUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

import static com.zzzlew.constant.RedisConstant.SESSION_REPLACED_CHANNEL_PREFIX;
import static com.zzzlew.constant.RedisConstant.SYSTEM_MESSAGE_BROADCAST;

/**
 * @Auther: zzzlew
 * @Date: 2026/2/8 - 02 - 08 - 22:50
 * @Description: com.zzzlew.listener
 * @version: 1.0
 */
@Slf4j
@Configuration
public class BroadCastListener {
    // 顶号通知状态码
    private static final int SESSION_REPLACED_CLOSE_CODE = 4001;

    @Resource
    private RedissonClient redissonClient;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @PostConstruct
    public void initBroadCastListener() {
        RTopic topic = redissonClient.getTopic(SYSTEM_MESSAGE_BROADCAST);
        topic.addListener(MessageResult.class, (channel, result) -> {
            Message response = result.getResponse();
            List<Long> receiverIds = result.getReceiverIds();

            // 只发送给本地的接收者
            for (Long receiverId : receiverIds) {
                for (Channel receiverChannel : ChannelManageUtil.getChannels(receiverId)) {
                    if (ChannelManageUtil.isCurrent(receiverChannel, stringRedisTemplate)) {
                        receiverChannel.writeAndFlush(response);
                    }
                }
            }
        });
    }

    /**
     * 订阅当前 Netty 节点的 Redis 顶号频道 {@code im:session:replaced:<nodeId>}。
     * 收到 im-auth 发布的通知后，交由 {@link #closeReplacedConnection(String)} 处理。
     *
     * @param nodeId 当前 Netty 节点的集群 ID
     */
    public void listenForSessionReplacement(String nodeId) {
        // StringCodec.INSTANCE：
        // 发送时：把 Java 的 String 编码成字节数组
        // 接收时：把字节数组解码回 String
        RTopic topic = redissonClient.getTopic(SESSION_REPLACED_CHANNEL_PREFIX + nodeId, StringCodec.INSTANCE);
        topic.addListener(String.class, (channel, notice) -> closeReplacedConnection(notice));
    }

    /**
     * 从该用户在本机的活动连接中匹配旧连接 ID，向命中的连接发送关闭码为 {@code 4001} 的
     * WebSocket 关闭帧，并在写操作完成后关闭连接。
     *
     * @param notice 顶号通知，格式为 JSON 数组 {@code [userId, oldConnectionId]}
     */
    private void closeReplacedConnection(String notice) {
        // 解析为 JSONArray，继承自 List<Object>
        var target = JSON.parseArray(notice);
        Long userId = target.getLong(0);
        String connectionId = target.getString(1);
        // 遍历该用户ID下连接的所有 channel
        for (Channel channel : ChannelManageUtil.getChannels(userId)) {
            // 判断 connectionId 是否一致
            if (!channel.isActive() || !channel.id().asLongText().equals(connectionId)) continue;
            channel.writeAndFlush(new CloseWebSocketFrame(SESSION_REPLACED_CLOSE_CODE, "session_replaced"))
                    .addListener(ChannelFutureListener.CLOSE);
            return;
        }
    }
}
