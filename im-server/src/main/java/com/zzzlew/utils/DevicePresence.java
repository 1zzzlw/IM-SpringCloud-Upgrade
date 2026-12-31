package com.zzzlew.utils;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.zzzlew.domain.response.DevicePresenceResponseVO;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.zzzlew.config.NettyConfig.NETTY_CLUSTER_ID;
import static com.zzzlew.constant.RedisConstant.*;

@Slf4j
public class DevicePresence {
    public static final int CONNECTION_IDLE_SECONDS = 90;
    private static final String CONNECTION_KEY_PREFIX = "im:device:presence:";
    private static final AttributeKey<DevicePresenceResponseVO> LAST_SNAPSHOT = AttributeKey.valueOf("im.devicePresence");
    private static final DefaultRedisScript<Long> REGISTER = script("register_device_presence.lua");
    private static final DefaultRedisScript<Long> REMOVE = script("remove_device_presence.lua");

    public enum Disconnect {
        STALE, LAST_DEVICE, OTHER_DEVICES_REMAIN
    }

    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/" + name));
        script.setResultType(Long.class);
        return script;
    }

    /**
     * WebSocket 握手完成后，执行 {@code register_device_presence.lua} 原子校验并登记连接。
     * 1. 脚本通过 {@code LOGIN_USERINFO_ACCESSTOKEN_KEY + accessToken} 检查 im-auth 写入的凭据是否仍存在，
     * 再确认它仍是该端会话的当前 Access Token，避免握手期间被替换的凭据登记旧连接。
     * 为什么要校验：假设 B 刚通过握手前的校验，还没登记路由，C 又用同一账号从桌面端登录了。
     * 这时 Redis 里的桌面端凭据已经换成 token-C。B 到 register() 时，Lua 会拒绝登记，返回 -1，im-server 随后关闭 B 的连接。
     * 2. 校验通过后，把本节点 ID 和连接 ID 写入 {@code USER_CLUSTER_MAPPING_KEY} 中对应端的路由，
     * 保留其他端的路由。随后更新在线用户集合及其过期时间，写入带过期时间的连接存活标记，
     * 并把连接 ID 写回该端会话，供后续识别当前连接。
     *
     * @return -1 表示凭据校验失败，调用方关闭连接。1 表示登记前没有设备路由，0 表示已有路由。
     */
    public static Long register(StringRedisTemplate redis, Long userId, Channel channel) {
        String deviceId = ChannelManageUtil.getDeviceId(channel);
        String accessToken = ChannelManageUtil.getAccessToken(channel);
        String connectionId = channel.id().asLongText();
        return redis.execute(REGISTER, List.of(USER_ONLINE_STATUS_KEY, USER_CLUSTER_MAPPING_KEY, LOGIN_USERINFO_ACCESSTOKEN_KEY + accessToken, deviceTokenKey(userId, deviceId), CONNECTION_KEY_PREFIX + connectionId), userId.toString(), deviceId, NETTY_CLUSTER_ID, connectionId, USER_ONLINE_STATUS_KEY_TTL.toString(), accessToken, String.valueOf(CONNECTION_IDLE_SECONDS));
    }

    public static Disconnect remove(StringRedisTemplate redis, Long userId, String deviceId, Channel channel) {
        String connectionId = channel.id().asLongText();
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        Long removed = redis.execute(REMOVE, List.of(USER_ONLINE_STATUS_KEY, USER_CLUSTER_MAPPING_KEY, USER_OFFLINE_INFO_KEY, CONNECTION_KEY_PREFIX + connectionId), userId.toString(), deviceId, connectionId, time);
        if (Long.valueOf(1).equals(removed)) return Disconnect.LAST_DEVICE;
        if (Long.valueOf(2).equals(removed)) return Disconnect.OTHER_DEVICES_REMAIN;
        return Disconnect.STALE;
    }

    public static void onHeartbeat(StringRedisTemplate redis, Channel channel) {
        try {
            redis.opsForValue().set(CONNECTION_KEY_PREFIX + channel.id().asLongText(), "1", Duration.ofSeconds(CONNECTION_IDLE_SECONDS));
            pushSnapshot(redis, channel);
        } catch (RuntimeException e) {
            log.warn("更新设备在线状态失败", e);
        }
    }

    /**
     * 查询该账号的桌面端和 App 是否在线，向指定连接推送一份设备在线快照。
     * 握手完成后用于初始化状态，收到心跳或跨节点通知时用于刷新状态。
     *
     * @param redis 用于查询连接路由、端会话和连接存活标记
     * @param channel 接收快照的 WebSocket 连接
     */
    public static void pushSnapshot(StringRedisTemplate redis, Channel channel) {
        // 心跳和 MQ 通知可能从不同线程触发。交给该连接的 EventLoop，依次完成查询、比较和写出。
        channel.eventLoop().execute(() -> {
            try {
                // 连接可写且仍与该端会话的当前 connectionId 匹配时，才发送状态。
                if (!channel.isWritable() || !ChannelManageUtil.isCurrent(channel, redis)) return;
                Long userId = ChannelManageUtil.getUser(channel).getId();
                // MQ 通知只触发重查。即使通知迟到，也按任务执行时 Redis 中的状态生成快照。
                DevicePresenceResponseVO snapshot = snapshot(redis, userId);
                // 每条连接各自记录最近一次提交写入的快照，状态完全相同时跳过本次推送。
                var last = channel.attr(LAST_SNAPSHOT);
                if (snapshot.equals(last.get())) return;
                last.set(snapshot);
                channel.writeAndFlush(snapshot).addListener(future -> {
                    // 写失败时清除本次记录，让下次触发可以重发。若已有更新的快照，保留新记录。
                    if (!future.isSuccess()) last.compareAndSet(snapshot, null);
                });
            } catch (RuntimeException e) {
                log.warn("推送设备在线状态失败", e);
            }
        });
    }

    private static DevicePresenceResponseVO snapshot(StringRedisTemplate redis, Long userId) {
        DevicePresenceResponseVO snapshot = new DevicePresenceResponseVO();
        // 默认两端均为离线。先按用户查找桌面端和 App 对应的连接路由。
        Object encodedRoutes = redis.opsForHash().get(USER_CLUSTER_MAPPING_KEY, userId.toString());
        if (encodedRoutes == null || !encodedRoutes.toString().startsWith("{")) return snapshot;
        JSONObject routes = JSON.parseObject(encodedRoutes.toString());
        List<String> devices = List.of(DESKTOP_CLIENT, APP_CLIENT).stream().filter(routes::containsKey).toList();
        if (devices.isEmpty()) return snapshot;

        // 路由里的连接 ID 用来拼出存活键。批量查到某端的存活键仍存在时，才将该端标为在线。
        List<String> keys = devices.stream().map(id -> CONNECTION_KEY_PREFIX + routes.getJSONArray(id).getString(1)).toList();
        List<String> live = redis.opsForValue().multiGet(keys);
        for (int i = 0; i < devices.size(); i++) {
            if (live.get(i) == null) continue;
            if (DESKTOP_CLIENT.equals(devices.get(i))) snapshot.setDesktopOnline(true);
            else snapshot.setAppOnline(true);
        }
        return snapshot;
    }

    public static Map<String, List<String>> groupByNode(Object encodedRoutes, String excludedConnection) {
        Map<String, List<String>> nodes = new LinkedHashMap<>();
        // 校验：入参为空，或者字符串不是以 { 开头（不是合法json对象），直接返回空map
        if (encodedRoutes == null || !encodedRoutes.toString().startsWith("{")) return nodes;
        // 转成JSONObject
        JSONObject routes = JSON.parseObject(encodedRoutes.toString());
        // 遍历外层key：deviceId
        for (String deviceId : routes.keySet()) {
            // JSONArray下标1：connectionId
            var route = routes.getJSONArray(deviceId);
            // 如果当前连接id 不等于要排除的连接，才走分组
            String connectionId = route.getString(1);
            if (!connectionId.equals(excludedConnection)) {
                nodes.computeIfAbsent(route.getString(0), node -> new ArrayList<>()).add(connectionId);
            }
        }
        return nodes;
    }
}
