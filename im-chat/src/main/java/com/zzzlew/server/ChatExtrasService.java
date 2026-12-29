package com.zzzlew.server;

import com.zzzlew.domain.entity.GroupConversation;
import com.zzzlew.domain.vo.GroupInviteResult;
import com.zzzlew.domain.vo.MessageVO;
import com.zzzlew.mapper.ChatExtrasMapper;
import com.zzzlew.mapper.ConversationMapper;
import com.zzzlew.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class ChatExtrasService {
    private final ChatExtrasMapper mapper;
    private final ConversationMapper conversations;
    private final ConversationService conversationService;

    public List<MessageVO> replies(Long id, Long before) {
        MessageVO root = requireReadable(mapper.activeMessage(id));
        return mapper.replies(root.getConversationId(), id, before);
    }

    public List<Map<String, Object>> versions(Long id) {
        MessageVO message = requireFile(requireReadable(mapper.activeMessage(id)));
        var versions = new ArrayList<>(mapper.versions(id));
        var original = new LinkedHashMap<String, Object>();
        original.put("versionNumber", 1);
        original.put("fileId", message.getFileId());
        original.put("fileName", message.getFileName());
        original.put("fileSize", message.getFileSize());
        original.put("remoteUrl", message.getRemoteUrl());
        original.put("createdAt", message.getSendTime());
        versions.add(original);
        return versions;
    }

    public MessageVO lockVersionTarget(Long id) {
        requireFile(requireReadable(mapper.activeMessage(id)));
        MessageVO message = requireFile(requireReadable(mapper.lockActiveMessage(id)));
        if (!userId().equals(message.getSenderId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有文件发布者可以更新版本");
        }
        return message;
    }

    private MessageVO requireReadable(MessageVO message) {
        if (message == null || !mapper.canReadConversation(message.getConversationId(), userId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "消息不存在或当前无法查看");
        }
        return message;
    }

    private MessageVO requireFile(MessageVO message) {
        if (!Integer.valueOf(5).equals(message.getMsgType()) || !Integer.valueOf(1).equals(message.getSendStatus())
                || message.getRemoteUrl() == null || conversations.selectGroupDetail(message.getConversationId()) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "只有已发送的群文件支持版本管理");
        }
        return message;
    }

    public Map<String, String> joinState(Long momentId) {
        String groupId = requireLinkedGroup(momentId);
        return Map.of("groupId", groupId, "status", joinStatus(groupId));
    }

    public List<Map<String, String>> linkableGroups() {
        return mapper.linkableGroups(userId());
    }

    @Transactional
    public Map<String, String> requestJoin(Long momentId) {
        String groupId = requireLinkedGroup(momentId);
        GroupConversation group = conversations.selectGroupDetailForUpdate(groupId);
        if (group == null || !groupId.equals(mapper.linkedGroup(momentId))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "帖子关联的群已变更");
        }
        String status = joinStatus(groupId);
        if (!"member".equals(status) && !"pending".equals(status)) {
            mapper.requestJoin(groupId, userId(), momentId);
            status = "pending";
        }
        return Map.of("groupId", groupId, "status", status);
    }

    public List<Map<String, Object>> pendingJoins(String groupId) {
        requireGroupOwner(conversations.selectGroupDetail(groupId));
        return mapper.pendingJoins(groupId);
    }

    @Transactional
    public GroupInviteResult decideJoin(String groupId, Long applicantId, boolean approved) {
        // 和现有批量邀请使用同一把群记录锁，审批、加成员和写会话一起提交。
        GroupConversation group = conversations.selectGroupDetailForUpdate(groupId);
        requireGroupOwner(group);
        if (!"pending".equals(mapper.joinStatus(groupId, applicantId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该申请已处理");
        }
        GroupInviteResult result = new GroupInviteResult(0, null, List.of());
        if (approved && conversations.selectMemberRole(groupId, applicantId) == null) {
            if (group.getMaxMember() != null && group.getMemberCount() != null
                    && group.getMemberCount() >= group.getMaxMember()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "群人数已满");
            }
            // 审批和直接邀请共用头像快照，避免并发入群时用旧头像覆盖新成员列表。
            result = conversationService.batchInviteMembers(groupId, List.of(applicantId), true);
        }
        mapper.decideJoin(groupId, applicantId, approved ? "approved" : "rejected");
        return result;
    }

    private String requireLinkedGroup(Long momentId) {
        String groupId = mapper.linkedGroup(momentId);
        if (groupId == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该帖子未关联可加入的群");
        return groupId;
    }

    private String joinStatus(String groupId) {
        if (conversations.selectMemberRole(groupId, userId()) != null) return "member";
        String status = mapper.joinStatus(groupId, userId());
        return "pending".equals(status) || "rejected".equals(status) ? status : "available";
    }

    private void requireGroupOwner(GroupConversation group) {
        if (group == null || !userId().equals(group.getOwnerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有群主可以处理入群申请");
        }
    }

    private Long userId() {
        return UserHolder.getUser().getId();
    }
}
