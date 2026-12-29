package com.zzzlew.server;

import com.zzzlew.domain.dto.UserBaseDTO;
import com.zzzlew.domain.entity.GroupConversation;
import com.zzzlew.domain.vo.GroupInviteResult;
import com.zzzlew.domain.vo.MessageVO;
import com.zzzlew.mapper.ChatExtrasMapper;
import com.zzzlew.mapper.ConversationMapper;
import com.zzzlew.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ChatExtrasServiceTest {
    private final ChatExtrasMapper mapper = mock(ChatExtrasMapper.class);
    private final ConversationMapper conversations = mock(ConversationMapper.class);
    private final ConversationService groupService = mock(ConversationService.class);
    private final ChatExtrasService service = new ChatExtrasService(mapper, conversations, groupService);

    @BeforeEach
    void setUser() {
        UserBaseDTO user = new UserBaseDTO();
        user.setId(1L);
        UserHolder.save(user);
    }

    @AfterEach
    void clearUser() {
        UserHolder.removeUser();
    }

    @Test
    void repliesRequireAccessToOriginalConversation() {
        MessageVO root = new MessageVO();
        root.setConversationId("g_100");
        when(mapper.activeMessage(10L)).thenReturn(root);
        assertThrows(ResponseStatusException.class, () -> service.replies(10L, null));
        verify(mapper, never()).replies(anyString(), anyLong(), isNull());

        when(mapper.canReadConversation("g_100", 1L)).thenReturn(true);
        when(mapper.replies("g_100", 10L, 20L)).thenReturn(List.of(new MessageVO()));
        assertEquals(1, service.replies(10L, 20L).size());
    }

    @Test
    void onlyGroupOwnerCanApproveAndRepeatedApprovalDoesNotAddMembers() {
        GroupConversation group = new GroupConversation();
        group.setOwnerId(2L);
        when(conversations.selectGroupDetailForUpdate("g_100")).thenReturn(group);
        assertThrows(ResponseStatusException.class, () -> service.decideJoin("g_100", 3L, true));
        verifyNoInteractions(groupService);

        group.setOwnerId(1L);
        when(mapper.joinStatus("g_100", 3L)).thenReturn("pending", "approved");
        when(conversations.selectMemberRole("g_100", 3L)).thenReturn(null);
        var avatarSnapshot = new GroupInviteResult(1, "avatar-ticket", List.of("https://example.test/avatar"));
        when(groupService.batchInviteMembers("g_100", List.of(3L), true)).thenReturn(avatarSnapshot);
        assertEquals(avatarSnapshot, service.decideJoin("g_100", 3L, true));
        assertThrows(ResponseStatusException.class, () -> service.decideJoin("g_100", 3L, true));
        verify(groupService).batchInviteMembers("g_100", List.of(3L), true);
        verify(mapper).decideJoin("g_100", 3L, "approved");
    }

    @Test
    void onlyTheOriginalSenderCanPublishAFileVersion() {
        MessageVO root = new MessageVO();
        root.setConversationId("g_100");
        root.setSenderId(2L);
        root.setMsgType(5);
        root.setSendStatus(1);
        root.setRemoteUrl("https://example.test/file");
        when(mapper.activeMessage(10L)).thenReturn(root);
        when(mapper.lockActiveMessage(10L)).thenReturn(root);
        when(conversations.selectGroupDetail("g_100")).thenReturn(new GroupConversation());
        when(mapper.canReadConversation("g_100", 1L)).thenReturn(true);
        assertThrows(ResponseStatusException.class, () -> service.lockVersionTarget(10L));
    }
}
