package com.zzzlew.mapper;

import com.zzzlew.domain.vo.MessageVO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

@Mapper
public interface ChatExtrasMapper {
    // 群会话是否出现在会话列表与成员资格无关，群消息访问以群成员表为准。
    @Select("""
            select exists (
                select 1 from conversation c where c.id = #{conversationId} and c.user_id = #{userId}
                and (c.type = 0 or (c.type = 1 and exists (
                    select 1 from group_member gm where gm.group_id = c.target_id and gm.user_id = c.user_id
                )))
            )
            """)
    boolean canReadConversation(@Param("conversationId") String conversationId, @Param("userId") Long userId);

    @Select("select * from message where id = #{id} and is_revoked = 0")
    MessageVO activeMessage(Long id);

    @Select("select * from message where id = #{id} and is_revoked = 0 for update")
    MessageVO lockActiveMessage(Long id);

    @Select("""
            select * from message
            where conversation_id = #{conversationId} and quote_msg_id = #{id}
                and is_revoked = 0 and send_status = 1 and msg_type between 1 and 6
                and (#{before} is null or id < #{before})
            order by id desc limit 50
            """)
    List<MessageVO> replies(@Param("conversationId") String conversationId, @Param("id") Long id,
                            @Param("before") Long before);

    @Select("""
            select version_number as versionNumber, file_id as fileId, file_name as fileName,
                   file_size as fileSize, remote_url as remoteUrl, created_at as createdAt
            from message_file_version where message_id = #{id} order by version_number desc
            """)
    List<Map<String, Object>> versions(Long id);

    @Select("select coalesce(max(version_number), 1) + 1 from message_file_version where message_id = #{id}")
    int nextVersion(Long id);

    @Select("select exists(select 1 from message_file_version where message_id = #{id} and file_id = #{fileId})")
    boolean hasVersion(@Param("id") Long id, @Param("fileId") String fileId);

    @Insert("""
            insert into message_file_version (message_id, version_number, file_id, file_name, file_size, remote_url)
            values (#{id}, #{number}, #{fileId}, #{name}, #{size}, #{url})
            """)
    void insertVersion(@Param("id") Long id, @Param("number") int number, @Param("fileId") String fileId,
                       @Param("name") String name, @Param("size") long size, @Param("url") String url);

    @Select("""
            select g.id from moments m
            join group_conversation g on g.id = m.linked_group_id
            join group_member author on author.group_id = g.id and author.user_id = m.user_id
            where m.id = #{momentId} and m.is_deleted = 0
            """)
    String linkedGroup(Long momentId);

    @Select("""
            select g.id, g.group_name as name, g.group_avatar as avatar
            from group_member gm join group_conversation g on g.id = gm.group_id
            where gm.user_id = #{userId} order by g.group_name, g.id
            """)
    List<Map<String, String>> linkableGroups(Long userId);

    @Select("select status from moment_group_join_request where group_id = #{groupId} and applicant_id = #{userId}")
    String joinStatus(@Param("groupId") String groupId, @Param("userId") Long userId);

    @Insert("""
            insert into moment_group_join_request (group_id, applicant_id, moment_id)
            values (#{groupId}, #{userId}, #{momentId})
            on duplicate key update moment_id = #{momentId}, requested_at = current_timestamp, status = 'pending'
            """)
    void requestJoin(@Param("groupId") String groupId, @Param("userId") Long userId, @Param("momentId") Long momentId);

    @Select("""
            select cast(r.applicant_id as char) as userId, u.username as username,
                   u.avatar as avatar, r.requested_at as requestedAt
            from moment_group_join_request r join user_auth u on u.user_id = r.applicant_id
            where r.group_id = #{groupId} and r.status = 'pending'
            order by r.requested_at, r.applicant_id limit 100
            """)
    List<Map<String, Object>> pendingJoins(String groupId);

    @Update("""
            update moment_group_join_request set status = #{status}
            where group_id = #{groupId} and applicant_id = #{userId} and status = 'pending'
            """)
    int decideJoin(@Param("groupId") String groupId, @Param("userId") Long userId, @Param("status") String status);
}
