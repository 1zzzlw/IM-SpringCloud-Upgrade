package com.zzzlew.utils;

import com.zzzlew.properties.MinIOConfigProperties;
import io.minio.*;
import io.minio.messages.DeleteError;
import io.minio.messages.DeleteObject;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * @Auther: zzzlew
 * @Date: 2025/12/13 - 12 - 13 - 18:10
 * @Description: com.zzzlew.zzzimserver.utils
 * @version: 1.0
 */
@Slf4j
public class MinIOFileStorgeUtil {

    @Resource
    private MinioClient minioClient;

    @Resource
    private MinIOConfigProperties minIOConfigProperties;

    private final static String separator = "/";

    /**
     * 构建文件路径
     *
     * @param filename 文件名
     * @return 文件路径 格式：yyyy/MM/dd/filename
     */
    public String buildFilePath(String filename) {
        StringBuilder stringBuilder = new StringBuilder(50);
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy/MM/dd");
        String todayStr = sdf.format(new Date());
        stringBuilder.append(todayStr).append(separator);
        stringBuilder.append(filename);
        return stringBuilder.toString();
    }

    // 上传用户头像到minio
    public void uploadAvatar(String minioUserAvatarPath, MultipartFile avatarBlob) {
        try {
            putAvatar(minioUserAvatarPath, avatarBlob.getInputStream(), avatarBlob.getSize(), avatarBlob.getContentType());
        } catch (Exception e) {
            log.error("上传文件出错,bucket:{}", minIOConfigProperties.getAvatarBucket(), e);
        }
    }

    public void uploadAvatar(String objectPath, byte[] png) {
        try {
            putAvatar(objectPath, new ByteArrayInputStream(png), png.length, "image/png");
        } catch (Exception e) {
            throw new IllegalStateException("群头像上传失败", e);
        }
    }

    private void putAvatar(String objectPath, InputStream input, long size, String contentType) throws Exception {
        try (input) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minIOConfigProperties.getAvatarBucket())
                    .object(objectPath)
                    .stream(input, size, -1)
                    .contentType(contentType)
                    .build());
        }
    }

    // 上传笔记中的图片
    public void uploadFavoriteImage(String minioImagePath, MultipartFile imageBlob) {
        try {
            // 根据分块文件的流存入minio
            PutObjectArgs putObjectArgs = PutObjectArgs.builder()
                    // 存储桶名称
                    .bucket(minIOConfigProperties.getFavoriteBucket())
                    // 存入minio的路径对象
                    .object(minioImagePath)
                    // 输入流
                    .stream(imageBlob.getInputStream(), imageBlob.getSize(), -1)
                    // 内容类型
                    .contentType(imageBlob.getContentType()).build();
            minioClient.putObject(putObjectArgs);
        } catch (Exception e) {
            e.printStackTrace();
            log.error("上传文件出错,bucket:{}错误信息:{}", minIOConfigProperties.getFavoriteBucket(), e.getMessage());
        }
    }

    // 上传朋友圈中的图片
    public void uploadMomentsImage(String minioImagePath, MultipartFile imageBlob) {
        try {
            // 根据分块文件的流存入minio
            PutObjectArgs putObjectArgs = PutObjectArgs.builder()
                    // 存储桶名称
                    .bucket(minIOConfigProperties.getMomentsBucket())
                    // 存入minio的路径对象
                    .object(minioImagePath)
                    // 输入流
                    .stream(imageBlob.getInputStream(), imageBlob.getSize(), -1)
                    // 内容类型
                    .contentType(imageBlob.getContentType()).build();
            minioClient.putObject(putObjectArgs);
        } catch (Exception e) {
            e.printStackTrace();
            log.error("上传文件出错,bucket:{}错误信息:{}", minIOConfigProperties.getMomentsBucket(), e.getMessage());
        }
    }

    // 缩略图与原文件存于同桶，写入失败必须传递给调用方，不能返回虚假成功。
    public void uploadMessagePreview(String objectPath, MultipartFile preview, Integer fileType, String contentType) {
        try (java.io.InputStream stream = preview.getInputStream()) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(getBucketName(fileType)).object(objectPath)
                    .stream(stream, preview.getSize(), -1).contentType(contentType).build());
        } catch (Exception e) {
            throw new IllegalStateException("预览图上传失败", e);
        }
    }

    // 上传文件分块到minio
    public void uploadFileChunk(String minioFileChunkPath, MultipartFile chunkBlob, Integer fileType) {
        try {
            // 根据分块文件的流存入minio
            PutObjectArgs putObjectArgs = PutObjectArgs.builder()
                    // 存储桶名称
                    .bucket(getBucketName(fileType))
                    // 存入minio的路径对象
                    .object(minioFileChunkPath)
                    // 输入流
                    .stream(chunkBlob.getInputStream(), chunkBlob.getSize(), -1)
                    // 内容类型 TODO 后续根据文件类型动态设置，文件分块默认没有类型
                    .contentType(chunkBlob.getContentType()).build();
            // 上传文件分块到minio
            minioClient.putObject(putObjectArgs);
        } catch (Exception e) {
            e.printStackTrace();
            log.error("上传文件出错,bucket:{},objectName:{},错误信息:{}", getBucketName(fileType), minioFileChunkPath,
                    e.getMessage());
            // 写对象失败时不能让调用方记录一个并不存在的分块。
            throw new IllegalStateException("上传文件分块失败", e);
        }
    }

    /**
     * 合并文件分块
     *
     * @param minioFilePath minio文件路径 格式：yyyy/MM/dd/filename
     * @param chunkCount    分块数量
     */
    public void mergeFileChunks(String minioFilePath, String minioFileChunkPath, int chunkCount, Integer fileType) {
        // 从minio中获得所有的分块文件
        List<ComposeSource> sources = new ArrayList<>();
        for (int i = 0; i < chunkCount; i++) {
            sources.add(ComposeSource.builder().bucket(getBucketName(fileType)).object(minioFileChunkPath + i).build());
        }

        ComposeObjectArgs composeObjectArgs =
                ComposeObjectArgs.builder().bucket(getBucketName(fileType)).object(minioFilePath).sources(sources).build();

        try {
            minioClient.composeObject(composeObjectArgs);
        } catch (Exception e) {
            e.printStackTrace();
            log.error("合并文件出错,bucket:{},objectName:{},错误信息:{}", getBucketName(fileType), minioFilePath, e.getMessage());
            throw new RuntimeException(e);
        }
    }

    /**
     * 清除文件分块
     *
     * @param minioFileChunkPath minio文件分块路径 格式：yyyy/MM/dd/filename/
     * @param chunkCount         分块数量
     */
    public void clearChunkFlies(String minioFileChunkPath, int chunkCount, Integer fileType) {
        Iterable<DeleteObject> objects = Stream.iterate(0, i -> ++i).limit(chunkCount)
                .map(i -> new DeleteObject(minioFileChunkPath + i)).collect(Collectors.toList());

        RemoveObjectsArgs removeObjectsArgs =
                RemoveObjectsArgs.builder().bucket(getBucketName(fileType)).objects(objects).build();

        try {
            // 防止命名冲突
            Iterable<Result<DeleteError>> results = minioClient.removeObjects(removeObjectsArgs);
            results.forEach(f -> {
                try {
                    DeleteError deleteError = f.get();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            });
        } catch (Exception e) {
            e.printStackTrace();
            log.error("清除文件分块出错,bucket:{},objectName:{},错误信息:{}", getBucketName(fileType), minioFileChunkPath,
                    e.getMessage());
            throw new RuntimeException(e);
        }
    }

    public long getMessageFileSize(String path, Integer fileType) {
        try {
            return minioClient.statObject(StatObjectArgs.builder().bucket(getBucketName(fileType)).object(path).build()).size();
        } catch (Exception e) {
            throw new IllegalStateException("无法读取已上传的文件", e);
        }
    }

    public String getBucketName(Integer fileType) {
        switch (fileType) {
            case 2 -> {
                return minIOConfigProperties.getImageBucket();
            }
            case 3 -> {
                return minIOConfigProperties.getVideoBucket();
            }
            case 4 -> {
                return minIOConfigProperties.getAudioBucket();
            }
            case 5 -> {
                return minIOConfigProperties.getFileBucket();
            }
            default -> throw new IllegalArgumentException("不支持的文件类型编码：" + fileType);
        }
    }

}
