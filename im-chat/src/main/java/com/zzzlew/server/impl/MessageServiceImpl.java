package com.zzzlew.server.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.IdUtil;
import com.zzzlew.domain.dto.FileChunkInfoDTO;
import com.zzzlew.domain.dto.FileMessageDTO;
import com.zzzlew.domain.dto.MessageDTO;
import com.zzzlew.domain.entity.Message;
import com.zzzlew.domain.vo.MessageVO;
import com.zzzlew.mapper.ConversationMapper;
import com.zzzlew.mapper.ChatExtrasMapper;
import com.zzzlew.mapper.MessageMapper;
import com.zzzlew.properties.MinIOConfigProperties;
import com.zzzlew.server.MessageService;
import com.zzzlew.server.ChatExtrasService;
import com.zzzlew.utils.MinIOFileStorgeUtil;
import com.zzzlew.utils.UserHolder;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.zzzlew.constant.RedisConstant.*;


/**
 * @Auther: zzzlew
 * @Date: 2025/11/15 - 11 - 15 - 23:52
 * @Description: com.zzzlew.zzzimserver.server.impl
 * @version: 1.0
 */
@Slf4j
@Service
public class MessageServiceImpl implements MessageService {

    @Resource
    private MessageMapper messageMapper;
    @Resource
    private ConversationMapper conversationMapper;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private MinIOFileStorgeUtil minIOFileStorgeUtil;
    @Resource
    private MinIOConfigProperties minIOConfigProperties;

    @Resource
    private ChatExtrasService chatExtrasService;
    @Resource
    private ChatExtrasMapper chatExtrasMapper;

    /**
     * 热数据预加载消息列表，当前限额100条
     *
     * @param conversationIds 会话id列表
     * @return 消息列表
     */
    @Override
    public List<MessageVO> initMessageList(String conversationIds, Boolean isInit) {
        // 获取当前登录用户的id
        Long userId = UserHolder.getUser().getId();
        // 从redis中获取当前用户的离线时间
        Map<Object, Object> entries = stringRedisTemplate.opsForHash().entries(USER_OFFLINE_INFO_KEY);
        String quitTime;
        // 如果redis中不存在该值的信息，或者已经标记了是初始化，那么就直接返回空列表
        if (entries.get(userId.toString()) == null || isInit) {
            // redis中不存在该值的信息，或者已经标记了是初始化
            quitTime = null;
        } else {
            quitTime = entries.get(userId.toString()).toString();
        }
        log.info("需要初始化加载的会话id为：{}，离线时间为：{}", conversationIds, quitTime);
        List<String> conversationIdList = List.of(conversationIds.split(","));
        // 查询会话内的消息列表
        List<Message> messageList = messageMapper.initMessageList(conversationIdList, quitTime);

        List<MessageVO> messageVOList = new ArrayList<>();

        // 转换为消息VO列表
        for (Message message : messageList) {
            log.info("初始化加载的消息为：{}", message);
            MessageVO messageVO = BeanUtil.copyProperties(message, MessageVO.class);
            messageVOList.add(messageVO);
        }

        return messageVOList;
    }

    @Override
    public List<MessageVO> pullMessageList(String conversationId, Long maxMessageId) {
        // 查询会话内的消息列表
        List<Message> messageList = messageMapper.pullMessageList(conversationId, maxMessageId);

        // 转换为消息VO列表
        List<MessageVO> messageVOList = messageList.stream().map(Message -> BeanUtil.copyProperties(Message, MessageVO.class)).collect(Collectors.toList());

        log.info("从数据库中查询到的消息列表为：{}", messageVOList);

        return messageVOList;
    }

    @Transactional
    @Override
    public MessageVO sendMessage(MessageDTO messageDTO) {
        // 保留 Handler 设置的 sendTime，确保 WS 推送和 DB 存储时间一致
        LocalDateTime sendTime = messageDTO.getSendTime();
        if (sendTime == null) {
            sendTime = LocalDateTime.now();
            messageDTO.setSendTime(sendTime);
        }

        Integer msgType = messageDTO.getMsgType();
        boolean isSystem = java.util.Objects.equals(msgType, 99);
        // 红包消息和文本消息
        boolean isText = java.util.Objects.equals(msgType, 1) || java.util.Objects.equals(msgType, 6);
        boolean isFile = !isText && !isSystem;
        messageDTO.setSendStatus(1);

        if (isFile) {
            String bucketName = minIOFileStorgeUtil.getBucketName(msgType);
            String remotePath = messageDTO.getRemotePath();
            messageDTO.setBucket(bucketName);
            messageDTO.setSendStatus(0);
            messageDTO.setRemoteUrl(minIOConfigProperties.getEndpoint() + "/" + bucketName + "/" + remotePath);
        }

        // 入库（send_time 已在 DTO 中设置，与 WS 推送的时间一致）
        // INSERT IGNORE：返回受影响行数，0 表示记录已存在（如文件消息经 REST API 预存）
        int inserted = messageMapper.saveMessage(messageDTO);

        // 仅在新插入时才更新会话状态，避免文件消息被 REST + MQ 双重调用导致 unread_count 重复递增
        if (inserted > 0 && !isSystem) {
            String conversationId = messageDTO.getConversationId();
            if (conversationId.startsWith("g_")) {
                List<String> receiverIds = conversationMapper.selectGroupNumber(conversationId);
                conversationMapper.updateGroupConversationStatus(conversationId, messageDTO.getContent(), sendTime,
                        receiverIds, messageDTO.getId(), messageDTO.getSenderId());
            } else {
                String receiverId = messageDTO.getReceiverId();
                conversationMapper.updateConversationStatus(conversationId, messageDTO.getContent(), sendTime,
                        receiverId, messageDTO.getId());
            }
        }
        MessageVO vo = isFile ? BeanUtil.copyProperties(messageDTO, MessageVO.class)
                : new MessageVO();
        vo.setId(messageDTO.getId());
        vo.setConversationId(messageDTO.getConversationId());
        vo.setSenderId(messageDTO.getSenderId());
        vo.setReceiverId(messageDTO.getReceiverId());
        vo.setMsgType(msgType);
        vo.setSubType(messageDTO.getSubType());
        vo.setSendStatus(messageDTO.getSendStatus());
        vo.setSendTime(sendTime);
        if (isText || isSystem) {
            vo.setContent(messageDTO.getContent());
        }
        return vo;
    }

    /**
     * 生成上传凭证
     *
     * @param fileId 文件id
     * @return 凭证id
     */
    @Override
    public Map<String, Object> verifyFileUploadToken(String fileId, String sourceFileId, Integer fileType,
                                                     Long resumeMessageId) {
        Long senderId = UserHolder.getUser().getId();
        String savedPath = null;
        if (resumeMessageId != null) {
            Message saved = getFileUploadMessage(fileId, sourceFileId, fileType, resumeMessageId, senderId);
            savedPath = saved.getRemotePath();
            // 合并成功但客户端丢失响应时，可直接继续投递这条消息。
            if (canReuseFile(savedPath, fileType, saved.getFileSize())) {
                return Map.of("alreadyUploaded", true, "minioFilePath", savedPath);
            }
            if (!savedPath.endsWith("/" + fileId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该文件无法恢复上传，请重新发送");
            }
        } else if (sourceFileId != null && fileType != null && fileType >= 2 && fileType <= 5) {
            String path = messageMapper.findSentFilePath(sourceFileId, senderId, fileType);
            if (path != null && canReuseFile(path, fileType, null)) {
                return Map.of("alreadyUploaded", true, "minioFilePath", path);
            }
        }
        // 创建凭证的redis目录
        String verifyKey = FILE_UPLOAD_VERIFY_KEY + fileId;
        // 同一发送者续传时续期有效凭证，已开始的分片请求仍可使用它。
        String owner = senderId.toString();
        boolean sameOwner = owner.equals(stringRedisTemplate.opsForValue().get(verifyKey + ":owner"));
        String verify = sameOwner ? stringRedisTemplate.opsForValue().get(verifyKey) : null;
        if (verify == null) verify = String.valueOf(IdUtil.getSnowflakeNextId());
        stringRedisTemplate.opsForValue().set(verifyKey, verify, FILE_UPLOAD_VERIFY_KEY_TTL, TimeUnit.MINUTES);
        // 创建该文件id的redis目录结构
        String fileIdKey = FILE_CHUNK_INDEX_KEY + fileId;
        // 分块索引不可能存在负数，因此使用-1创建索引
        stringRedisTemplate.opsForZSet().add(fileIdKey, "-1", -1);
        // 设置过期时间
        stringRedisTemplate.expire(fileIdKey, FILE_CHUNK_INDEX_KEY_TTL, TimeUnit.MINUTES);
        // 创建存入minio的文件路径
        String minioFilePath = savedPath;
        if (minioFilePath == null && sameOwner) {
            minioFilePath = stringRedisTemplate.opsForValue().get(verifyKey + ":path");
        }
        if (minioFilePath == null) minioFilePath = minIOFileStorgeUtil.buildFilePath(fileId);
        // 预览对象路径由服务端决定，客户端不能传入任意覆盖路径。
        stringRedisTemplate.opsForValue().set(verifyKey + ":path", minioFilePath,
                FILE_CHUNK_INDEX_KEY_TTL, TimeUnit.MINUTES);
        stringRedisTemplate.opsForValue().set(verifyKey + ":owner", owner,
                FILE_CHUNK_INDEX_KEY_TTL, TimeUnit.MINUTES);
        return Map.of("verify", verify, "minioFilePath", minioFilePath);
    }

    private Message getFileUploadMessage(String fileId, String sourceFileId, Integer fileType,
                                         Long messageId, Long senderId) {
        if (sourceFileId == null || fileType == null || fileType < 2 || fileType > 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "续传请求缺少文件信息");
        }
        String expected = DigestUtils.md5DigestAsHex(
                ("message:" + messageId + ":" + sourceFileId).getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(fileId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传任务与消息不匹配");
        }
        Message message = messageMapper.findFileUploadMessage(messageId, senderId, sourceFileId, fileType);
        if (message == null || message.getRemotePath() == null || message.getRemotePath().isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到可续传的文件消息");
        }
        return message;
    }

    private boolean canReuseFile(String path, Integer type, Long expectedSize) {
        // 媒体秒传需要原文件和封面都存在，存储中的对象才是最终依据。
        try {
            long size = minIOFileStorgeUtil.getMessageFileSize(path, type);
            return size > 0 && (expectedSize == null || size == expectedSize) &&
                    (type > 3 || minIOFileStorgeUtil.getMessageFileSize(path + ".preview", type) > 0);
        } catch (IllegalStateException e) {
            return false;
        }
    }

    @Override
    public String uploadPreview(MultipartFile preview, String fileId, String verify, Integer fileType) {
        if (!java.util.Objects.equals(fileType, 2) && !java.util.Objects.equals(fileType, 3)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅图片和视频支持预览");
        }
        String key = FILE_UPLOAD_VERIFY_KEY + fileId;
        String expected = stringRedisTemplate.opsForValue().get(key);
        String path = stringRedisTemplate.opsForValue().get(key + ":path");
        if (expected == null || !expected.equals(verify) || path == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "上传凭证无效或已过期");
        }
        if (preview.isEmpty() || preview.getSize() > 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "预览图大小必须在1MB以内");
        }
        // 仅读图像头检查格式和尺寸，不解码完整像素，限制预览资源开销。
        String contentType;
        try (java.io.InputStream stream = preview.getInputStream();
             javax.imageio.stream.ImageInputStream input = javax.imageio.ImageIO.createImageInputStream(stream)) {
            java.util.Iterator<javax.imageio.ImageReader> readers = javax.imageio.ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("不支持的图片格式");
            javax.imageio.ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                String format = reader.getFormatName();
                if (!format.equalsIgnoreCase("JPEG") && !format.equalsIgnoreCase("PNG")) {
                    throw new IOException("仅支持JPEG或PNG预览");
                }
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > 1024 || height > 1024) {
                    throw new IOException("预览图长宽不能超过1024像素");
                }
                contentType = format.equalsIgnoreCase("PNG") ? "image/png" : "image/jpeg";
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "预览图格式或尺寸无效", e);
        }
        minIOFileStorgeUtil.uploadMessagePreview(path + ".preview", preview, fileType, contentType);
        return minIOConfigProperties.getEndpoint() + "/" + minIOFileStorgeUtil.getBucketName(fileType) + "/" + path + ".preview";
    }

    @Override
    public void updateSendStatus(Long messageId, String fileId, Integer sendStatus) {
        if (!Integer.valueOf(1).equals(sendStatus) && !Integer.valueOf(2).equals(sendStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件发送状态无效");
        }
        Long senderId = UserHolder.getUser().getId();
        if (messageId == null) {
            if (fileId == null || fileId.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少文件消息 ID");
            }
            // 旧客户端只传文件 ID，只有能唯一定位消息时才允许更新。
            List<Long> ids = messageMapper.findFileMessageIds(fileId, senderId);
            if (ids.size() != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "请使用消息 ID 更新文件状态");
            }
            messageId = ids.get(0);
        }
        messageMapper.updateSendStatus(messageId, senderId, sendStatus);
    }

    @Override
    public void recallMessage(String conversationId, Long messageId) {
        // 直接删除这条消息
        messageMapper.deleteMessage(conversationId, messageId);
    }

    @Override
    public void uploadFileChunk(MultipartFile chunkBlob, FileChunkInfoDTO fileChunkInfoDTO) {
        Integer chunkIndex = fileChunkInfoDTO.getChunkIndex();
        String chunkHash = fileChunkInfoDTO.getChunkHash();
        // 文件的唯一标识
        String fileHash = fileChunkInfoDTO.getFileId();
        Integer fileType = fileChunkInfoDTO.getFileType();
        String verify = fileChunkInfoDTO.getVerify();

        // 根据文件hash，查询该文件的上传凭证
        String verifyKey = FILE_UPLOAD_VERIFY_KEY + fileHash;
        String realVerify = stringRedisTemplate.opsForValue().get(verifyKey);
        if (realVerify == null || !realVerify.equals(verify)) {
            // 没有该凭证
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "verify invalid");
        }

        byte[] bytes = null;
        try {
            bytes = chunkBlob.getBytes();
        } catch (IOException e) {
            log.error("上传文件分块消息失败: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "read chunk failed");
        }
        // 计算接收分片的md5值
        String md5Digest = DigestUtils.md5DigestAsHex(bytes);
        if (!chunkHash.equals(md5Digest)) {
            log.error("md5计算值{}与前端传递的{}不相同", md5Digest, chunkHash);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "chunk hash mismatch");
        } else {
            log.info("第{}个分片校验成功", chunkIndex);
        }

        // 构建minio文件分块路径
        String minioFileChunkPath = "file-chunk/" + fileHash + "/" + chunkIndex;

        // 将文件分块文件存入minio中
        minIOFileStorgeUtil.uploadFileChunk(minioFileChunkPath, chunkBlob, fileType);

        String key = FILE_CHUNK_INDEX_KEY + fileHash;
        // 分片文件写入成功之后，将分片索引信息写入redis
        stringRedisTemplate.opsForZSet().add(key, chunkIndex.toString(), chunkIndex);
        // 设置过期时间
        stringRedisTemplate.expire(key, FILE_CHUNK_INDEX_KEY_TTL, TimeUnit.MINUTES);
        stringRedisTemplate.expire(verifyKey, FILE_UPLOAD_VERIFY_KEY_TTL, TimeUnit.MINUTES);
        stringRedisTemplate.expire(verifyKey + ":path", FILE_CHUNK_INDEX_KEY_TTL, TimeUnit.MINUTES);
        stringRedisTemplate.expire(verifyKey + ":owner", FILE_CHUNK_INDEX_KEY_TTL, TimeUnit.MINUTES);
    }

    @Override
    public List<Integer> checkUploaded(String verify, String fileId) {
        // 根据文件hash，查询该文件的上传凭证
        String verifyKey = FILE_UPLOAD_VERIFY_KEY + fileId;
        String realVerify = stringRedisTemplate.opsForValue().get(verifyKey);
        if (realVerify == null || !realVerify.equals(verify)) {
            // 没有该凭证
            throw new RuntimeException("凭证不对");
        }
        String key = FILE_CHUNK_INDEX_KEY + fileId;
        Set<String> chunkIndices = stringRedisTemplate.opsForZSet().rangeByScore(key, 0, Double.POSITIVE_INFINITY);
        if (chunkIndices == null || chunkIndices.isEmpty()) {
            // TODO 后期添加从minio查询已上传的分片索引
            return new ArrayList<>();
        }
        // 将 Set<String> 转换为 List<Integer>
        List<Integer> uploadedIndices = chunkIndices.stream().map(Integer::parseInt).collect(Collectors.toList());
        return uploadedIndices;
    }

    @Override
    @Transactional
    public void mergeFile(FileMessageDTO fileMessageDTO) {
        Long versionOf = fileMessageDTO.getVersionOf();
        if (versionOf != null) {
            mergeFileVersion(fileMessageDTO, versionOf);
            return;
        }
        mergeChunks(fileMessageDTO);
    }

    private void mergeFileVersion(FileMessageDTO file, Long messageId) {
        MessageVO original = chatExtrasService.lockVersionTarget(messageId);
        String fileId = file.getFileHash();
        String name = file.getFileName();
        Integer chunkCount = file.getChunkCount();
        if (!Integer.valueOf(5).equals(file.getFileType()) || fileId == null || !fileId.matches("[0-9a-f]{32}")
                || fileId.equals(original.getFileId()) || name == null || name.isBlank() || name.length() > 255
                || name.contains("/") || name.contains("\\") || chunkCount == null || chunkCount < 1
                || file.getVerify() == null || file.getMinioFilePath() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件版本信息无效");
        }
        String key = FILE_UPLOAD_VERIFY_KEY + fileId;
        if (!file.getVerify().equals(stringRedisTemplate.opsForValue().get(key))
                || !file.getMinioFilePath().equals(stringRedisTemplate.opsForValue().get(key + ":path"))
                || !UserHolder.getUser().getId().toString().equals(stringRedisTemplate.opsForValue().get(key + ":owner"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "文件上传凭证无效");
        }
        // 原消息行锁串行登记版本，同一次合并请求重试时不重复新增版本。
        if (chatExtrasMapper.hasVersion(messageId, fileId)) return;
        String path = file.getMinioFilePath();
        mergeChunks(file);
        String url = minIOConfigProperties.getEndpoint() + "/" + minIOFileStorgeUtil.getBucketName(5) + "/" + path;
        chatExtrasMapper.insertVersion(messageId, chatExtrasMapper.nextVersion(messageId), fileId, name,
                minIOFileStorgeUtil.getMessageFileSize(path, 5), url);
    }

    private void mergeChunks(FileMessageDTO fileMessageDTO) {
        String fileHash = fileMessageDTO.getFileHash();
        Integer fileType = fileMessageDTO.getFileType();
        Integer chunkCount = fileMessageDTO.getChunkCount();
        // 创建存入minio的文件路径
        String minioFilePath = fileMessageDTO.getMinioFilePath();
        // 分块文件所在路径
        String minioFileChunkPath = "file-chunk/" + fileHash + "/";
        // 合并文件分块
        minIOFileStorgeUtil.mergeFileChunks(minioFilePath, minioFileChunkPath, chunkCount, fileType);
        try {
            // 先移除已上传索引，再删分块，下一次发送不会跳过已删除的分块。
            stringRedisTemplate.delete(FILE_CHUNK_INDEX_KEY + fileHash);
            minIOFileStorgeUtil.clearChunkFlies(minioFileChunkPath, chunkCount, fileType);
        } catch (RuntimeException e) {
            log.warn("清理已合并的文件分块失败，fileId={}", fileHash, e);
        }
    }

    @Override
    public void clearHistoryMessage(String conversationId) {
        Long senderId = UserHolder.getUser().getId();
        messageMapper.clearHistoryMessage(senderId, conversationId);
    }
}
