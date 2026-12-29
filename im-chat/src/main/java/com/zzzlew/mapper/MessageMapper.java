package com.zzzlew.mapper;


import com.zzzlew.domain.dto.MessageDTO;
import com.zzzlew.domain.entity.Message;
import com.zzzlew.domain.vo.MessageVO;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * @Auther: zzzlew
 * @Date: 2025/11/15 - 11 - 15 - 23:53
 * @Description: com.zzzlew.zzzimserver.mapper
 * @version: 1.0
 */
public interface MessageMapper {
    /**
     * 初始化会话内的消息列表
     *
     * @param conversationIdList 会话id列表
     * @param quitTime           退出时间
     * @return 消息VO列表
     */
    List<Message> initMessageList(List<String> conversationIdList, String quitTime);


    /**
     * 拉取会话内的消息列表
     *
     * @param conversationId 会话id
     * @param maxMessageId   最大消息id
     * @return 消息VO列表
     */
    List<Message> pullMessageList(String conversationId, Long maxMessageId);

    /**
     * 保存消息
     *
     * @param messageDTO 消息DTO
     * @return 受影响行数（INSERT IGNORE：0 表示已存在，1 表示新插入）
     */
    int saveMessage(MessageDTO messageDTO);

    /**
     * 获取会话内的消息列表
     *
     * @param conversationId 会话id
     * @return 消息VO列表
     */
    List<MessageVO> getMessageList(String conversationId);

    /**
     * 更新文件消息发送状态
     *
     * @param messageId  消息 ID
     * @param senderId   发送者 ID
     * @param sendStatus 发送状态
     */
    void updateSendStatus(@Param("messageId") Long messageId, @Param("senderId") Long senderId,
                          @Param("sendStatus") Integer sendStatus);

    List<Long> findFileMessageIds(@Param("fileId") String fileId, @Param("senderId") Long senderId);

    String findSentFilePath(@Param("fileId") String fileId, @Param("senderId") Long senderId,
                            @Param("fileType") Integer fileType);

    Message findFileUploadMessage(@Param("messageId") Long messageId, @Param("senderId") Long senderId,
                                  @Param("fileId") String fileId, @Param("fileType") Integer fileType);

    /**
     * 清空历史消息
     *
     * @param senderId           发送者id
     * @param conversationId 会话id
     */
    void clearHistoryMessage(Long senderId, String conversationId);

    /**
     * 删除消息
     *
     * @param conversationId 会话id
     * @param messageId      消息id
     */
    void deleteMessage(String conversationId, Long messageId);

}
