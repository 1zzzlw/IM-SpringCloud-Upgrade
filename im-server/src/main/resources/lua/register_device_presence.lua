-- KEYS：在线用户集合、用户路由、Access Token 信息、设备 Token 索引、连接存活标记。
-- ARGV：用户 ID、设备 ID、节点 ID、连接 ID、在线 TTL（秒）、设备绑定的 Access Token、连接存活 TTL（秒）。
-- 握手期间凭据可能被同端的新登录替换，写入路由前再次确认 Token 有效。
if redis.call('EXISTS', KEYS[3]) == 0 then return -1 end
if redis.call('HGET', KEYS[4], 'access') ~= ARGV[6] then
    return -1
end

local ok, routes = pcall(cjson.decode, redis.call('HGET', KEYS[2], ARGV[1]) or '{}')
if not ok or type(routes) ~= 'table' then routes = {} end
-- 按写入前的路由判断是否首次上线，同端重连只覆盖该端的路由。
local first = next(routes) == nil
routes[ARGV[2]] = {ARGV[3], ARGV[4]}
redis.call('HSET', KEYS[2], ARGV[1], cjson.encode(routes))
-- 单条连接的存活标记由心跳续期，下面的 EXPIRE 刷新的是整个在线用户集合。
redis.call('SET', KEYS[5], '1', 'EX', ARGV[7])
redis.call('SADD', KEYS[1], ARGV[1])
redis.call('EXPIRE', KEYS[1], ARGV[5])
-- 记录该端当前的连接 ID，后续收发消息时据此识别已被替换的连接。
redis.call('HSET', KEYS[4], 'connectionId', ARGV[4], 'nodeId', ARGV[3])
-- 两种返回值都代表登记成功，1 表示此前没有路由，0 表示此前已有路由。
return first and 1 or 0
