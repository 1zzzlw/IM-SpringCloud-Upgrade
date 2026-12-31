package com.zzzlew.server.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.RandomUtil;
import com.alibaba.fastjson.JSON;
import com.zzzlew.client.ChatClient;
import com.zzzlew.client.PayClient;
import com.zzzlew.client.SocialClient;
import com.zzzlew.config.KaptchaConfig;
import com.zzzlew.constant.JwtClaimsConstant;
import com.zzzlew.constant.MessageConstant;
import com.zzzlew.domain.dto.UserBaseDTO;
import com.zzzlew.domain.dto.UserLoginDTO;
import com.zzzlew.domain.dto.UserRegisterDTO;
import com.zzzlew.domain.dto.UserProfileUpdateDTO;
import com.zzzlew.domain.vo.UserProfileVO;
import com.zzzlew.domain.entity.UserAuth;
import com.zzzlew.domain.entity.UserInfo;
import com.zzzlew.domain.vo.FriendRelationVO;
import com.zzzlew.domain.vo.UserInfoVO;
import com.zzzlew.domain.vo.UserSearchVO;
import com.zzzlew.exception.*;
import com.zzzlew.mapper.UserMapper;
import com.zzzlew.properties.JwtProperties;
import com.zzzlew.properties.MinIOConfigProperties;
import com.zzzlew.result.TokenResult;
import com.zzzlew.server.UserService;
import com.zzzlew.utils.JwtUtil;
import com.zzzlew.utils.MinIOFileStorgeUtil;
import com.zzzlew.utils.RegexUtils;
import com.zzzlew.utils.UserHolder;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.zzzlew.constant.RedisConstant.*;


/**
 * @Auther: zzzlew
 * @Date: 2025/11/6 - 11 - 06 - 23:08
 * @Description: com.zzzlew.zzzimserver.server.impl
 * @version: 1.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final SocialClient socialClient;

    private final ChatClient chatClient;

    private final PayClient payClient;

    @Resource
    private UserMapper userMapper;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private JwtProperties jwtproperties;
    @Resource
    private MinIOFileStorgeUtil minIOFileStorgeUtil;
    @Resource
    private MinIOConfigProperties minIOConfigProperties;

    @Override
    public UserProfileVO currentProfile() {
        UserInfo user = userMapper.selectProfileById(UserHolder.getUser().getId());
        if (user == null) throw new BaseException("用户不存在");
        return BeanUtil.copyProperties(user, UserProfileVO.class);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserProfileVO updateProfile(UserProfileUpdateDTO profile) {
        Long userId = UserHolder.getUser().getId();
        UserProfileVO current = currentProfile();
        String username = profile.getUsername() == null ? current.getUsername() : profile.getUsername().trim();
        Integer gender = profile.getGender() == null ? current.getGender() : profile.getGender();
        if (gender == null) gender = -1;
        String address = profile.getAddress() == null ? current.getAddress() : profile.getAddress().trim();
        if (username == null || username.isEmpty() || username.length() > 32) {
            throw new BaseException("昵称长度需在1-32个字符之间");
        }
        if (gender != null && gender != -1 && gender != 0 && gender != 1) {
            throw new BaseException("性别选项无效");
        }
        if (address != null && address.length() > 255) {
            throw new BaseException("地址不能超过255个字符");
        }
        String account = profile.getAccount() == null ? "" : profile.getAccount().trim();
        String email = profile.getEmail() == null ? "" : profile.getEmail().trim();
        if (!account.matches("^[A-Za-z0-9_]{1,64}$")) {
            throw new BaseException("账号限64位以内的字母、数字或下划线");
        }
        if (!email.isEmpty() && (email.length() > 100 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))) {
            throw new BaseException("请输入有效的邮箱地址");
        }
        if (profile.getBirthday() != null && profile.getBirthday().isAfter(LocalDate.now())) {
            throw new BaseException("生日不能晚于今天");
        }
        UserInfo occupied = userMapper.getByAccount(account);
        if (occupied != null && !userId.equals(occupied.getId())) {
            throw new BaseException("该账号已被使用");
        }
        if (!email.isEmpty() && userMapper.emailInUse(email, userId)) {
            throw new BaseException("该邮箱已被使用");
        }
        try {
            // 两份账号资料必须同一事务更新；空邮箱存 NULL，允许多个用户不填写邮箱。
            userMapper.updateProfile(userId, account, email.isEmpty() ? null : email, profile.getBirthday(), username, gender, address);
            userMapper.updateAuthProfile(userId, account, username, gender);
        } catch (DuplicateKeyException ex) {
            throw new BaseException("账号或邮箱已被使用，请修改后重试");
        }
        return currentProfile();
    }

    private static final DefaultRedisScript<Long> tokenAtomicScript;

    static {
        // 提前读取lua文件，提高效率
        tokenAtomicScript = new DefaultRedisScript<>();
        // 设置lua脚本文件的位置
        tokenAtomicScript.setLocation(new ClassPathResource("lua/login_token_atomic_operation.lua"));
        // 指定返回值
        tokenAtomicScript.setResultType(Long.class);
    }

    @Override
    public UserInfoVO login(UserLoginDTO userLoginDTO, String deviceId, HttpServletResponse response) {
        String account = userLoginDTO.getAccount();
        String password = userLoginDTO.getPassword();
        String verifyCode = userLoginDTO.getVerifyCode();

        UserInfo userInfo = userMapper.getByAccount(account);

        if (userInfo == null) {
            // 账号不存在
            throw new AccountNotFoundException(MessageConstant.ACCOUNT_NOT_FOUND);
        }

        // TODO 密码解密处理
        if (!password.equals(userInfo.getPassword())) {
            throw new PasswordErrorException(MessageConstant.PASSWORD_ERROR);
        }

        // 从redis中获取验证码，并进行判断
        String code = stringRedisTemplate.opsForValue().get(LOGIN_CODE_KEY + verifyCode);
        if (code == null || !code.equals(verifyCode)) {
            throw new PasswordErrorException(MessageConstant.VERIFYCODE_ERROR);
        }

        // 构建用户信息对象
        UserInfoVO userInfoVO = UserInfoVO.builder().id(userInfo.getId()).username(userInfo.getUsername()).avatar(userInfo.getAvatar()).account(userInfo.getAccount()).phone(userInfo.getPhone()).gender(userInfo.getGender()).build();

        return completeLogin(userInfoVO, deviceId, "", response);
    }

    private void storeFriendListId(Long userId) {
        String friendListKey = USER_FRIEND_LIST_KEY + userId;
        // 登录成功，查询该用户的好友列表，并存入redis中
        List<FriendRelationVO> friendRelationVOList = socialClient.initFriendList(true).getData();
        if (CollectionUtils.isEmpty(friendRelationVOList)) {
            return; // 跳过后续操作，避免空集合传入Redis
        }
        // TODO 暂时先只存好友的id，以后有需要在进行扩展或者改善
        Set<String> friendIdSet = friendRelationVOList.stream().map(vo -> vo.getFriendId().toString()).collect(Collectors.toSet());
        // 将好友列表存储到redis中
        stringRedisTemplate.opsForSet().add(friendListKey, friendIdSet.toArray(new String[0]));
        // 设置好友列表的过期时间
        stringRedisTemplate.expire(friendListKey, USER_FRIEND_LIST_KEY_TTL, TimeUnit.MINUTES);
    }

    /**
     * 处理用户登录界面获取验证码的操作
     *
     * @param response HttpServletResponse对象
     */
    @Override
    public void createCode(HttpServletResponse response) {
        // 生成验证码文本
        String code = KaptchaConfig.kaptchaProducer().createText();
        // 生成验证码图片
        BufferedImage captchaImage = KaptchaConfig.kaptchaProducer().createImage(code);

        String key = LOGIN_CODE_KEY + code;

        // 将验证码信息存入到redis中
        stringRedisTemplate.opsForValue().set(key, code, LOGIN_CODE_TTL, TimeUnit.MINUTES);

        log.info("生成的验证为：{}", code);

        // 设置响应内容类型，告诉浏览器“这次返回的是 JPEG 图片”
        response.setContentType("image/jpeg");

        // 禁止浏览器缓存验证码（避免刷新后还是旧图片）
        response.setHeader("Cache-Control", "no-store, no-cache");
        // 兼容老浏览器
        response.setHeader("Pragma", "no-cache");

        // 获取字节输出流，向客户端发送数据，把 BufferedImage（内存图片）转成二进制流，写进响应
        try (OutputStream os = response.getOutputStream()) {
            // ImageIO.write：把图片写入输出流，格式是 jpeg
            ImageIO.write(captchaImage, "jpeg", os);
            // 确保流里的数据全发送给前端
            os.flush();
        } catch (IOException e) {
            throw new LoginCodeGenerateException("验证码生成错误，请重新刷新");
        }
    }

    /**
     * 处理用户注册时点击注册的操作
     *
     * @param userRegisterDTO 用户注册信息
     */
    @Transactional
    @Override
    public UserAuth register(UserRegisterDTO userRegisterDTO, MultipartFile avatarFile, String deviceId, HttpServletResponse response) {
        // 随机生成一个不会重复的账号
        long timestamp = System.currentTimeMillis();
        String randomStr = RandomUtil.randomString(4);
        int randomNum = new Random().nextInt(90) + 10;
        String account = timestamp + randomStr + randomNum;

        // 随机生成账号
        userRegisterDTO.setAccount(account);

        UserInfo userInfo = BeanUtil.copyProperties(userRegisterDTO, UserInfo.class);

        Long userId = System.currentTimeMillis() * 1000L + RandomUtil.randomInt(1000);

        userInfo.setId(userId);

        // ID/ID.png
        String avatarName = userId + "/" + userId + "." + avatarFile.getContentType().split("/")[1];
        // 生成远端的存储路径 yyyy/m/d/ID/ID.png
        String baseUrl = minIOFileStorgeUtil.buildFilePath(avatarName);
        // 上传用户头像到minio服务端
        minIOFileStorgeUtil.uploadAvatar(baseUrl, avatarFile);
        // 生成本地存储远程路径
        String avatar = minIOConfigProperties.getEndpoint() + "/" + minIOConfigProperties.getAvatarBucket() + "/" + baseUrl;

        userInfo.setAvatar(avatar);

        userMapper.insertUserInfo(userInfo);

        UserInfoVO userInfoVO = BeanUtil.copyProperties(userRegisterDTO, UserInfoVO.class);
        UserAuth userAuth = BeanUtil.copyProperties(userRegisterDTO, UserAuth.class);

        userInfoVO.setId(userId);
        userInfoVO.setAvatar(avatar);
        userAuth.setUserId(userId);
        userAuth.setAvatar(avatar);
        userAuth.setGender(userRegisterDTO.getGender());
        userMapper.insertUserAuth(userAuth);
        log.info("主要用户信息：{}", userAuth);
        // 生成并存储用户登录信息在redis中
        TokenResult tokenResult = generateAndStoreWithUpdateToken(
                userInfoVO, deviceId, "", true);

        response.setHeader("Authorization", "Bearer " + tokenResult.getAccessToken());
        response.setHeader("refreshtoken", tokenResult.getRefreshToken());

        // 初始化钱包
        payClient.initWallet(userId);

        return userAuth;
    }

    /**
     * 处理用户注册时点击获取验证码的操作
     *
     * @param phone 手机号
     * @return 验证码
     */
    @Override
    public String createPhoneCode(String phone) {
        // 校验手机号格式
        if (RegexUtils.isPhoneInvalid(phone)) {
            throw new PhoneErrorException(MessageConstant.PHONE_ERROR);
        }

        // 查询数据库，看手机号是否存在
        // TODO 后期可以加上redis缓存，避免频繁查询数据库
        boolean exists = userMapper.getByPhone(phone);
        if (exists) {
            throw new PhoneAlreadyExistsException(MessageConstant.PHONE_ALREADY_EXISTS);
        }

        // 随机生成验证码
        String code = RandomUtil.randomNumbers(6);
        // 将验证码存入到redis中
        String codeKey = REGISTER_CODE_KEY + phone;
        stringRedisTemplate.opsForValue().set(codeKey, code, REGISTER_CODE_TTL, TimeUnit.MINUTES);
        log.info("随机生成的验证码为：{}", code);
        return code;
    }

    /**
     * 处理待登录界面点击确认登录的操作
     *
     * @param token    登录时生成的token
     * @param userId   用户id
     * @param response HttpServletResponse对象
     */
    @Override
    public UserInfoVO pendingLogin(String token, Long userId, String deviceId, HttpServletResponse response) {
        if (userId == null) throw new TokenExpiredException();
        Claims claims = refreshClaims(token, userId);
        String slot = claimedSlot(claims, deviceId);
        UserAuth userAuth = userMapper.selectUserInfoById(userId);
        if (userAuth == null) throw new TokenExpiredException();

        // 构建用户信息对象
        UserInfoVO userInfoVO = UserInfoVO.builder().id(userAuth.getUserId()).username(userAuth.getUsername()).avatar(userAuth.getAvatar()).account(userAuth.getAccount()).phone(userAuth.getPhone()).gender(userAuth.getGender()).build();

        return completeLogin(userInfoVO, slot, token, response);
    }

    private UserInfoVO completeLogin(UserInfoVO profile, String deviceId, String expectedRefresh,
                                     HttpServletResponse response) {
        UserHolder.save(BeanUtil.copyProperties(profile, UserBaseDTO.class));
        try {
            storeFriendListId(profile.getId());
        } finally {
            UserHolder.removeUser();
        }
        // 外部依赖准备完成后再轮换凭据，失败时可用旧凭据重试。
        TokenResult tokens = generateAndStoreWithUpdateToken(profile, deviceId, expectedRefresh, true);
        response.setHeader("Authorization", "Bearer " + tokens.getAccessToken());
        response.setHeader("refreshtoken", tokens.getRefreshToken());
        return profile;
    }

    @Override
    public void refreshToken(String token, Long userId, String deviceId, HttpServletResponse response) {
        Claims claims = refreshClaims(token, userId);
        UserBaseDTO user = UserHolder.getUser();
        if (user == null || !userId.equals(user.getId())) throw new TokenExpiredException();
        UserInfoVO profile = BeanUtil.copyProperties(user, UserInfoVO.class);
        String slot = claimedSlot(claims, deviceId);
        TokenResult tokens = generateAndStoreWithUpdateToken(profile, slot, token, false);
        response.setHeader("Authorization", "Bearer " + tokens.getAccessToken());
        response.setHeader("refreshtoken", tokens.getRefreshToken());
    }

    /**
     * 校验 Refresh Token 并删除其对应端的双 Token 记录和登录会话
     *
     * @param token 当前端的 Refresh Token
     */
    @Override
    public void logout(String token) {
        // 校验 Refresh Token 及其 Redis 记录，从凭据中确定用户和端类型。
        Claims claims = refreshClaims(token, null);
        Long userId = Long.valueOf(claims.get(JwtClaimsConstant.USER_ID).toString());
        // 传入空的新 Token 进入退出分支。Lua 复核该端仍绑定传入的 Refresh Token，
        // 再原子删除凭据和会话，防止迟到的退出请求删掉同端新登录的会话。
        updateDeviceTokens(userId, claimedSlot(claims, null), token, "", "", "", false);
    }

    private Claims refreshClaims(String token, Long userId) {
        Claims claims;
        try {
            claims = JwtUtil.parseJWT(jwtproperties.getFreshSecretKey(), token);
        } catch (Exception exception) {
            throw new TokenExpiredException();
        }
        if (claims == null || claims.get(JwtClaimsConstant.USER_ID) == null) throw new TokenExpiredException();
        String subject = claims.get(JwtClaimsConstant.USER_ID).toString();
        if (userId != null && !subject.equals(userId.toString())) throw new TokenExpiredException();
        Map<Object, Object> cached = stringRedisTemplate.opsForHash().entries(LOGIN_USERINFO_REFRESHTOKEN_KEY + token);
        if (!subject.equals(cached.get("id"))) throw new TokenExpiredException();
        return claims;
    }

    private String claimedSlot(Claims claims, String requestedSlot) {
        String slot = claims.get(DEVICE_ID_CLAIM, String.class);
        if (slot == null || (requestedSlot != null && !slot.equals(requestedSlot))) throw new TokenExpiredException();
        return slot;
    }

    @Override
    public List<UserAuth> getUserListByIds(List<Long> userIds) {
        return userMapper.selectUserAuthListByUserIdList(userIds);
    }

    // TODO 后期数据库分库，这里的查询需要分段查询
    @Override
    public UserSearchVO search(String number) {
        // 获得当前登录用户的信息，以便查询和好友的状态关系
        Long userId = UserHolder.getUser().getId();

        // 查询用户信息表，根据手机号或账号查询用户信息
        UserSearchVO userSearchVO = userMapper.getByPhoneOrAccount(userId, number);
        // 打印查询到的用户信息
        log.info("userSearchVO: {}", userSearchVO);
        // 检查用户是否存在
        if (userSearchVO == null) {
            log.info("用户不存在");
            return null;
        }
        if (userSearchVO.getIsFriend() == 0) {
            // 不是好友关系
            log.info("不是好友关系");
        } else {
            // 是好友关系
            log.info("是好友关系");
        }
        return userSearchVO;
    }

    private TokenResult generateAndStoreWithUpdateToken(UserInfoVO userInfoVO, String deviceId, String expectedRefresh,
                                                        boolean replaceConnection) {
        Map<String, Object> claims = new HashMap<>();
        Long userId = userInfoVO.getId();
        claims.put(JwtClaimsConstant.USER_ID, userId);
        claims.put("jti", UUID.randomUUID().toString());
        claims.put(DEVICE_ID_CLAIM, deviceId);
        claims.put(JwtClaimsConstant.USERNAME, userInfoVO.getUsername());
        claims.put(JwtClaimsConstant.ACCOUNT, userInfoVO.getAccount());
        claims.put(JwtClaimsConstant.AVATAR, userInfoVO.getAvatar());
        claims.put(JwtClaimsConstant.GENDER, userInfoVO.getGender());
        claims.put(JwtClaimsConstant.PHONE, userInfoVO.getPhone());
        // 生成长期token
        String refreshToken = JwtUtil.createJWT(jwtproperties.getFreshSecretKey(), jwtproperties.getRefreshExpiration(), claims);
        // 生成短期token
        String accessToken = JwtUtil.createJWT(jwtproperties.getAccessSecretKey(), jwtproperties.getAccessExpiration(), claims);

        updateDeviceTokens(userId, deviceId, expectedRefresh, accessToken, refreshToken,
                JSON.toJSONString(userInfoVO), replaceConnection);

        TokenResult tokenResult = new TokenResult();
        tokenResult.setAccessToken(accessToken);
        tokenResult.setRefreshToken(refreshToken);
        return tokenResult;
    }

    /**
     * 执行 {@code login_token_atomic_operation.lua}，在一次原子操作中更新指定端的登录凭据。
     * 1. 当 {@code expectedRefresh} 非空时，先确认它仍是该端当前的 Refresh Token，
     * 并且对应的 Redis 记录仍存在。校验失败返回 0，Java 将其按 Token 过期处理。
     * 2. 校验通过后删除已有的旧双 Token 记录。退出时传入空 Access Token，脚本删除该端会话。
     * 登录和刷新时则写入新的会话凭据，在两条 Token 记录中保存用户信息和端类型，并设置过期时间。
     * 3. 同端新登录时，脚本取出并清除该端会话中的旧连接 ID，只读
     * {@code USER_CLUSTER_MAPPING_KEY} 查找旧节点。路由里的连接 ID 一致时，才向旧节点发布顶号通知。
     * 刷新 Token 时保留连接 ID。新连接的路由由 im-server 在 WebSocket 握手完成后登记。
     * 4. 脚本返回 1 表示操作成功。
     */
    private void updateDeviceTokens(Long userId, String deviceId, String expectedRefresh,
                                    String access, String refresh, String profile, boolean replaceConnection) {
        List<String> keys = List.of(deviceTokenKey(userId, deviceId),
                LOGIN_USERINFO_ACCESSTOKEN_KEY + access, LOGIN_USERINFO_REFRESHTOKEN_KEY + refresh,
                LOGIN_USERINFO_REFRESHTOKEN_KEY + expectedRefresh, USER_CLUSTER_MAPPING_KEY);
        Long result = stringRedisTemplate.execute(tokenAtomicScript, keys, access, refresh,
                LOGIN_SLOT_TTL.toString(), LOGIN_USERINFO_ACCESSTOKEN_KEY_TTL.toString(),
                LOGIN_USERINFO_REFRESHTOKEN_KEY_TTL.toString(), profile, deviceId,
                replaceConnection ? "1" : "0", expectedRefresh, SESSION_REPLACED_CHANNEL_PREFIX, userId.toString());
        if (Long.valueOf(0).equals(result)) throw new TokenExpiredException();
        if (!Long.valueOf(1).equals(result)) throw new TokenGenerateException("Token生成与存储失败");
    }

}
