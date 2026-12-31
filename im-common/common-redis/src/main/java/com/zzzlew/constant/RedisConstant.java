package com.zzzlew.constant;

/**
 * @Auther: zzzlew
 * @Date: 2025/11/9 - 11 - 09 - 22:00
 * @Description: com.zzzlew.zzzimserver.constant
 * @version: 1.0
 */
public class RedisConstant {

    public static final Long LOGIN_SLOT_TTL = 36000L;
    public static final String DEVICE_ID_HEADER = "X-Device-Id";
    public static final String DEVICE_ID_CLAIM = "deviceId";
    public static final String DESKTOP_CLIENT = "desktop";
    public static final String APP_CLIENT = "app";
    private static final String LOGIN_DEVICE_TOKEN_KEY = "login:user:session:";

    public static String deviceTokenKey(Long userId, String deviceId) {
        return LOGIN_DEVICE_TOKEN_KEY + userId + ":" + deviceId;
    }

    public static final String LOGIN_CODE_KEY = "login:code:";
    public static final Long LOGIN_CODE_TTL = 2L;

    public static final String LOGIN_USERINFO_ACCESSTOKEN_KEY = "login:user:Info:accessToken:";
    public static final Long LOGIN_USERINFO_ACCESSTOKEN_KEY_TTL = 36000L;

    public static final String LOGIN_USERINFO_REFRESHTOKEN_KEY = "login:user:Info:refreshToken:";
    public static final Long LOGIN_USERINFO_REFRESHTOKEN_KEY_TTL = 36000L;

    public static final String REGISTER_CODE_KEY = "register:code:";
    public static final Long REGISTER_CODE_TTL = 2L;

    public static final String USER_FRIEND_LIST_KEY = "user:friend:list:";
    public static final Long USER_FRIEND_LIST_KEY_TTL = 2L;

    public static final String USER_ONLINE_STATUS_KEY = "user:online:status";
    // 270秒过期时间，因为用户在270秒内没有操作，就可以判断为用户不在线，对应心跳时间90秒
    public static final Long USER_ONLINE_STATUS_KEY_TTL = 270L;

    // 上传文件的凭证目录
    public static final String FILE_UPLOAD_VERIFY_KEY = "file:upload:verify:";
    public static final Long FILE_UPLOAD_VERIFY_KEY_TTL = 5L;

    // 分块文件目录的键
    public static final String FILE_CHUNK_INDEX_KEY = "file:chunk:index:";
    public static final Long FILE_CHUNK_INDEX_KEY_TTL = 60L;

    public static final String USER_OFFLINE_INFO_KEY = "user:offline:quitTime";

    public static final String SYSTEM_MESSAGE_BROADCAST = "system:message:broadcast";

    // Redis 顶号通知频道前缀，拼接目标 Netty 节点的 clusterId 后得到完整频道名
    public static final String SESSION_REPLACED_CHANNEL_PREFIX = "im:session:replaced:";

    public static final String USER_CLUSTER_MAPPING_KEY = "netty:websocket:cluster:info";
    public static final String USER_CONNECTION_MAPPING_KEY = "netty:websocket:connection:info";

    // 用户离线消息存储的集合
    public static final String USER_OFFLINE_MESSAGE_CONTENT_KEY = "user:offline:message:content:";
    public static final Long USER_OFFLINE_MESSAGE_KEY_TTL = 30L;

    // 朋友圈相关key
    public static final String MOMENTS_INFO_LIST_KEY = "moments:list:info:";
    public static final Long MOMENTS_INFO_LIST_KEY_TTL = 24 * 60 * 60L;
    // 排行榜，不需要添加过期时间
    public static final String MOMENTS_LIST_HOT_KEY = "moments:list:hot";
    public static final String MOMENTS_LIST_NEW_KEY = "moments:list:new";

    public static final String MOMENTS_COUNT_KEY = "moments:count:";
    public static final Long MOMENTS_COUNT_KEY_TTL = 24 * 60 * 60L;

    // 点赞列表，不需要过期时间
    public static final String MOMENTS_LIKE_KEY = "moments:like:";

    // 评论点赞列表，不需要过期时间
    public static final String MOMENTS_COMMENT_LIKE_KEY = "moments:comment:like:";

    // 红包相关key
    public static final String RED_PACKET_HASH_PREFIX = "red_packet:";
    // 红包 Redis 缓存 24 小时
    public static final long RED_PACKET_TTL = 24 * 60 * 60L;

    // 抢红包的用户集合
    public static final String RED_PACKET_GRAB_SET_PREFIX = "red_packet:%s:grabbed";

    public static final String REWARD_RESULT_IDEMPOTENT_PREFIX = "reward:result:";

}
