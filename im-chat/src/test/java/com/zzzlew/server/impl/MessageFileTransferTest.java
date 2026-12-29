package com.zzzlew.server.impl;

import com.zzzlew.domain.dto.FileMessageDTO;
import com.zzzlew.domain.dto.UserBaseDTO;
import com.zzzlew.domain.entity.Message;
import com.zzzlew.mapper.MessageMapper;
import com.zzzlew.utils.MinIOFileStorgeUtil;
import com.zzzlew.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.DigestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static com.zzzlew.constant.RedisConstant.FILE_CHUNK_INDEX_KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class MessageFileTransferTest {
    private final MessageMapper messages = mock(MessageMapper.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
    private final MinIOFileStorgeUtil files = mock(MinIOFileStorgeUtil.class);
    private final MessageServiceImpl service = new MessageServiceImpl();

    @BeforeEach
    void setUp() {
        UserBaseDTO user = new UserBaseDTO();
        user.setId(7L);
        UserHolder.save(user);
        ReflectionTestUtils.setField(service, "messageMapper", messages);
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redis);
        ReflectionTestUtils.setField(service, "minIOFileStorgeUtil", files);
    }

    @AfterEach
    void clearUser() {
        UserHolder.removeUser();
    }

    @Test
    void aCompletedObjectCanBeReusedOnlyIfStorageStillHasIt() {
        when(messages.findSentFilePath("same-file", 7L, 5)).thenReturn("old/file");
        when(files.getMessageFileSize("old/file", 5)).thenReturn(128L)
                .thenThrow(new IllegalStateException("missing object"));
        when(files.buildFilePath("new-upload")).thenReturn("new/file");
        assertEquals(Map.of("alreadyUploaded", true, "minioFilePath", "old/file"),
                service.verifyFileUploadToken("new-upload", "same-file", 5, null));
        assertEquals("new/file", service.verifyFileUploadToken("new-upload", "same-file", 5, null).get("minioFilePath"));
    }

    @Test
    void resumeKeepsTheSavedObjectPathAndRecognizesACompletedMerge() {
        String fileId = DigestUtils.md5DigestAsHex("message:42:same-file".getBytes(StandardCharsets.UTF_8));
        String originalPath = "earlier/day/" + fileId;
        var message = new Message();
        message.setRemotePath(originalPath);
        message.setFileSize(128L);
        when(messages.findFileUploadMessage(42L, 7L, "same-file", 5)).thenReturn(message);
        when(files.getMessageFileSize(originalPath, 5))
                .thenThrow(new IllegalStateException("missing object")).thenReturn(128L);

        var resumed = service.verifyFileUploadToken(fileId, "same-file", 5, 42L);
        assertEquals(originalPath, resumed.get("minioFilePath"));
        assertEquals(Map.of("alreadyUploaded", true, "minioFilePath", originalPath),
                service.verifyFileUploadToken(fileId, "same-file", 5, 42L));
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> service.verifyFileUploadToken("unrelated-upload", "same-file", 5, 42L))
                .getStatusCode().value());
    }

    @Test
    void mergeRemovesTheRecordedIndicesBeforeDeletingParts() {
        var upload = new FileMessageDTO();
        upload.setFileHash("upload");
        upload.setMinioFilePath("new/file");
        upload.setFileType(5);
        upload.setChunkCount(2);

        service.mergeFile(upload);

        var order = inOrder(redis, files);
        order.verify(files).mergeFileChunks("new/file", "file-chunk/upload/", 2, 5);
        order.verify(redis).delete(FILE_CHUNK_INDEX_KEY + "upload");
        order.verify(files).clearChunkFlies("file-chunk/upload/", 2, 5);
    }

    @Test
    void repeatedFilesOnlyUpdateTheChosenMessageAndRejectAmbiguousOldRequests() {
        service.updateSendStatus(42L, null, 2);
        verify(messages).updateSendStatus(42L, 7L, 2);

        when(messages.findFileMessageIds("same-file", 7L)).thenReturn(List.of(41L, 42L));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.updateSendStatus(null, "same-file", 2)).getStatusCode().value());
        verify(messages, never()).updateSendStatus(41L, 7L, 2);
    }
}
