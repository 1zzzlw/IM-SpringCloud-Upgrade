package com.zzzlew.server.impl;

import com.zzzlew.domain.dto.MomentsDTO;
import com.zzzlew.domain.dto.UserBaseDTO;
import com.zzzlew.domain.vo.MomentsVO;
import com.zzzlew.mapper.MomentsMapper;
import com.zzzlew.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;

import java.util.List;
import java.util.Set;

import static com.zzzlew.constant.RedisConstant.MOMENTS_LIST_HOT_KEY;
import static com.zzzlew.constant.RedisConstant.MOMENTS_LIST_NEW_KEY;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MomentsHotRankTest {
    @Mock
    private MomentsMapper mapper;
    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ZSetOperations<String, String> rankings;
    @InjectMocks
    private MomentsServiceImpl service;

    @BeforeEach
    void setUp() {
        when(redis.opsForZSet()).thenReturn(rankings);
    }

    @AfterEach
    void clearUser() {
        UserHolder.removeUser();
    }

    @Test
    void publishingAddsThePostToBothRankings() {
        UserBaseDTO user = new UserBaseDTO();
        user.setId(1L);
        UserHolder.save(user);
        MomentsDTO post = new MomentsDTO();
        doAnswer(invocation -> {
            post.setId(105L);
            return null;
        }).when(mapper).insert(post);

        service.publish(post);

        var order = inOrder(mapper, rankings);
        order.verify(mapper).insert(post);
        order.verify(rankings).add(MOMENTS_LIST_NEW_KEY, "105", 105);
        order.verify(rankings).addIfAbsent(MOMENTS_LIST_HOT_KEY, "105", 0);
    }

    @Test
    void backfillAdvancesByIdAndOnlyAddsMissingMembers() {
        when(mapper.listHotRankEntries(0L, 500)).thenReturn(List.of(post(99L, 12), post(102L, 0)));
        when(mapper.listHotRankEntries(102L, 500)).thenReturn(List.of(post(104L, null)));
        when(mapper.listHotRankEntries(104L, 500)).thenReturn(List.of());

        service.backfillHotRank();

        verify(rankings).addIfAbsent(MOMENTS_LIST_HOT_KEY,
                Set.of(TypedTuple.of("99", 12.0), TypedTuple.of("102", 0.0)));
        verify(rankings).addIfAbsent(MOMENTS_LIST_HOT_KEY, Set.of(TypedTuple.of("104", 0.0)));
        verifyNoMoreInteractions(rankings);
    }

    private MomentsVO post(long id, Integer likes) {
        MomentsVO post = new MomentsVO();
        post.setId(id);
        post.setLikeCount(likes);
        return post;
    }
}
