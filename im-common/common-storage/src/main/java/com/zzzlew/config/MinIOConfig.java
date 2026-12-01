package com.zzzlew.config;

import com.zzzlew.properties.MinIOConfigProperties;
import com.zzzlew.utils.MinIOFileStorgeUtil;
import io.minio.MinioClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * @Auther: zzzlew
 * @Date: 2025/12/13 - 12 - 13 - 18:07
 * @Description: com.zzzlew.zzzimserver.config
 * @version: 1.0
 */
@AutoConfiguration
@EnableConfigurationProperties(MinIOConfigProperties.class)
public class MinIOConfig {

    @Bean
    public MinioClient buildMinioClient(MinIOConfigProperties minIOConfigProperties) {
        return MinioClient.builder().endpoint(minIOConfigProperties.getEndpoint())
                .credentials(minIOConfigProperties.getAccessKey(), minIOConfigProperties.getSecretKey()).build();
    }

    @Bean
    public MinioBucketInit minioBucketInit() {
        return new MinioBucketInit();
    }

    @Bean
    public MinIOFileStorgeUtil minIOFileStorgeUtil() {
        return new MinIOFileStorgeUtil();
    }

}
