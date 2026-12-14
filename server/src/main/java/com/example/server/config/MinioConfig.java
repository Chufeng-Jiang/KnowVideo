package com.example.server.config;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MinioConfig {

  private static final Logger log = LoggerFactory.getLogger(MinioConfig.class);

  @Bean
  public MinioClient minioClient(
      @Value("${minio.endpoint}") String endpoint,
      @Value("${minio.accessKey}") String accessKey,
      @Value("${minio.secretKey}") String secretKey,
      @Value("${minio.bucketName}") String bucketName,
      @Value("${minio.public-read:false}") boolean publicRead) {
    try {
      MinioClient client =
          MinioClient.builder().endpoint(endpoint).credentials(accessKey, secretKey).build();
      if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucketName).build())) {
        try {
          client.makeBucket(MakeBucketArgs.builder().bucket(bucketName).build());
        } catch (io.minio.errors.ErrorResponseException e) {
          if (!"BucketAlreadyOwnedByYou".equals(e.errorResponse().code())
              || !client.bucketExists(BucketExistsArgs.builder().bucket(bucketName).build()))
            throw e;
        }
        log.info("minio_bucket_created bucket={}", bucketName);
      }
      // Access media through short-lived presigned URLs (see MinioUtils.readableSource; one hour by
      // default).
      // The bucket does not need public reads. The old bucket-wide public-read policy allowed
      // private videos to bypass
      // AuthInterceptor and be downloaded anonymously, creating serious unauthorized access without
      // helping playback.
      // Explicitly ignore this switch and warn about misconfiguration.
      if (publicRead) {
        log.warn(
            "minio_public_read_ignored bucket={} reason=media_served_via_short_lived_presigned_url",
            bucketName);
      }
      return client;
    } catch (Exception e) {
      throw new IllegalStateException("MinIO initialization failed", e);
    }
  }
}
