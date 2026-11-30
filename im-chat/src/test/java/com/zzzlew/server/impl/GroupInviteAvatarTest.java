package com.zzzlew.server.impl;

import com.zzzlew.client.AuthClient;
import com.zzzlew.client.SocialClient;
import com.zzzlew.domain.dto.UserBaseDTO;
import com.zzzlew.domain.entity.GroupConversation;
import com.zzzlew.domain.vo.GroupInviteResult;
import com.zzzlew.domain.vo.GroupMemberVO;
import com.zzzlew.mapper.ConversationMapper;
import com.zzzlew.properties.MinIOConfigProperties;
import com.zzzlew.utils.MinIOFileStorgeUtil;
import com.zzzlew.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GroupInviteAvatarTest {
    private static final String GROUP = "g_100";
    private final ConversationMapper mapper = mock(ConversationMapper.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final MinIOFileStorgeUtil storage = mock(MinIOFileStorgeUtil.class);
    private final GroupConversation group = new GroupConversation();
    private final ConversationImpl service = new ConversationImpl(mock(AuthClient.class), mock(SocialClient.class));

    @BeforeEach
    void setUp() {
        group.setGroupAvatar("https://storage.example/avatar/old.png");
        when(mapper.selectGroupDetailForUpdate(GROUP)).thenReturn(group);
        when(mapper.selectMemberRole(GROUP, 1L)).thenReturn(0);
        when(redis.opsForValue()).thenReturn(values);
        var config = mock(MinIOConfigProperties.class);
        when(config.getEndpoint()).thenReturn("https://storage.example");
        when(config.getAvatarBucket()).thenReturn("avatar");
        ReflectionTestUtils.setField(service, "conversationMapper", mapper);
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redis);
        ReflectionTestUtils.setField(service, "minIOFileStorgeUtil", storage);
        ReflectionTestUtils.setField(service, "minIOConfigProperties", config);
        var user = new UserBaseDTO();
        user.setId(1L);
        UserHolder.save(user);
    }

    @AfterEach
    void clearUser() {
        UserHolder.removeUser();
    }

    @Test
    void countsOnlyInsertedMembersAndReturnsTheFirstNine() {
        when(mapper.selectGroupAvatarMembers(GROUP)).thenReturn(members(8), members(9));
        when(mapper.batchInsertGroupMembers(GROUP, List.of(8L, 9L, 10L), 0)).thenReturn(2);

        var result = service.batchInviteMembers(GROUP, List.of(8L, 9L, 9L, 10L), true);

        assertEquals(2, result.addedCount());
        assertNotNull(result.avatarTicket());
        assertEquals(9, result.avatarUrls().size());
        assertEquals("avatar-9", result.avatarUrls().get(8));
        verify(mapper).incrGroupMemberCountBy(GROUP, 2);
    }

    @Test
    void skipsAvatarWhenTheFirstNineDidNotChange() {
        when(mapper.selectGroupAvatarMembers(GROUP)).thenReturn(members(9));
        when(mapper.batchInsertGroupMembers(GROUP, List.of(10L), 0)).thenReturn(1);

        var result = service.batchInviteMembers(GROUP, List.of(10L), true);

        assertEquals(1, result.addedCount());
        assertNull(result.avatarTicket());
        verifyNoInteractions(redis, storage);
    }

    @Test
    void duplicateInviteDoesNotIncrementCountOrRequestAnAvatar() {
        when(mapper.selectGroupAvatarMembers(GROUP)).thenReturn(members(3));

        var result = service.batchInviteMembers(GROUP, List.of(3L, 3L), true);

        assertEquals(0, result.addedCount());
        assertNull(result.avatarTicket());
        verify(mapper, never()).incrGroupMemberCountBy(anyString(), anyInt());
        verifyNoInteractions(redis, storage);
    }

    @Test
    void staleAvatarCannotOverwriteAChangedMemberList() {
        when(mapper.selectGroupAvatarMembers(GROUP)).thenReturn(members(7), members(8), members(9));
        when(mapper.batchInsertGroupMembers(GROUP, List.of(8L), 0)).thenReturn(1);
        var result = service.batchInviteMembers(GROUP, List.of(8L), true);
        rememberTicket(result);

        assertNull(service.updateInvitedGroupAvatar(GROUP, result.avatarTicket(), mock(MockMultipartFile.class)));
        verifyNoInteractions(storage);
        verify(mapper, never()).updateGroupConversation(anyString(), anyString());
    }

    @Test
    void storesValidAvatarAndMarksConversationsForSync() {
        when(mapper.selectGroupAvatarMembers(GROUP)).thenReturn(members(8), members(9), members(9));
        when(mapper.batchInsertGroupMembers(GROUP, List.of(9L), 0)).thenReturn(1);
        var result = service.batchInviteMembers(GROUP, List.of(9L), true);
        rememberTicket(result);
        byte[] png = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        var file = new MockMultipartFile("avatar", "group.png", "image/png", png);

        String avatar = service.updateInvitedGroupAvatar(GROUP, result.avatarTicket(), file);

        assertTrue(avatar.startsWith("https://storage.example/avatar/g_100/"));
        assertNotEquals(group.getGroupAvatar(), avatar);
        verify(storage).uploadAvatar(endsWith(".png"), eq(png));
        verify(mapper).updateGroupConversation(GROUP, avatar);
        verify(mapper).touchGroupConversations(GROUP);
    }

    private void rememberTicket(GroupInviteResult result) {
        String key = "group:invite:avatar:" + result.avatarTicket();
        var value = ArgumentCaptor.forClass(String.class);
        verify(values).set(eq(key), value.capture(), eq(Duration.ofMinutes(5)));
        when(values.get(key)).thenReturn(value.getValue());
    }

    private static List<GroupMemberVO> members(int count) {
        return LongStream.rangeClosed(1, count).mapToObj(id -> {
            var member = new GroupMemberVO();
            member.setUserId(id);
            member.setAvatar("avatar-" + id);
            return member;
        }).toList();
    }
}
