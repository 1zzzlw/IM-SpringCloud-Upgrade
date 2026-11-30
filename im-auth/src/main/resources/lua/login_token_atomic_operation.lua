-- KEYS：端类型 Token 索引、新 access/refresh 信息、待轮换的 refresh 信息。
-- ARGV：新双 Token（退出时为空）、三项 TTL（分钟）、用户信息 JSON、端类型、是否替换连接、旧 refresh、顶号通知频道前缀、用户 ID。
local expected = ARGV[9]
local oldRefresh = redis.call('HGET', KEYS[1], 'refresh')

if expected ~= '' and (oldRefresh ~= expected or redis.call('EXISTS', KEYS[4]) == 0) then
    return 0
end

local fields = {}
if ARGV[1] ~= '' then
    local profile = cjson.decode(ARGV[6])
    profile.deviceId = ARGV[7]
    for k, v in pairs(profile) do
        if v ~= cjson.null and v ~= '' then
            fields[#fields + 1] = k
            fields[#fields + 1] = tostring(v)
        end
    end
end

local accessPrefix = 'login:user:Info:accessToken:'
local refreshPrefix = 'login:user:Info:refreshToken:'
local oldAccess = redis.call('HGET', KEYS[1], 'access')
if oldAccess then redis.call('DEL', accessPrefix .. oldAccess) end
if oldRefresh then redis.call('DEL', refreshPrefix .. oldRefresh) end

if ARGV[1] == '' then
    redis.call('DEL', KEYS[1])
    return 1
end

-- 同端新登录时记下旧连接，只通知旧连接所在节点。
local oldConnectionId, oldNodeId
if ARGV[8] == '1' then
    oldConnectionId = redis.call('HGET', KEYS[1], 'connectionId')
    oldNodeId = redis.call('HGET', KEYS[1], 'nodeId')
    redis.call('HDEL', KEYS[1], 'connectionId', 'nodeId')
end
redis.call('HSET', KEYS[1], 'access', ARGV[1], 'refresh', ARGV[2])
redis.call('EXPIRE', KEYS[1], tonumber(ARGV[3]) * 60)
redis.call('HSET', KEYS[2], unpack(fields))
redis.call('EXPIRE', KEYS[2], tonumber(ARGV[4]) * 60)
redis.call('HSET', KEYS[3], unpack(fields))
redis.call('EXPIRE', KEYS[3], tonumber(ARGV[5]) * 60)

if oldConnectionId and oldNodeId then
    -- 凭据已完成轮换，通知失败时仍可通过连接校验和客户端刷新发现失效。
    redis.pcall('PUBLISH', ARGV[10] .. oldNodeId, cjson.encode({ARGV[11], oldConnectionId}))
end
return 1
