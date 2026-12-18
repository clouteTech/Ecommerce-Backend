package com.shop.catalog.service;

import com.shop.catalog.config.AppProps;
import com.shop.common.web.ApiException;
import io.minio.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

/** Product images in MinIO. Type is decided by magic bytes; files are only returned through this service (bucket stays private). */
@Service
public class ImageStorage {
    private static final Logger log = LoggerFactory.getLogger(ImageStorage.class);
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    private final MinioClient minio; private final String bucket; private volatile boolean ready;

    public ImageStorage(MinioClient minio, AppProps p) { this.minio = minio; this.bucket = p.imageBucket(); }

    public static String detectType(byte[] b) {
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        throw ApiException.badRequest("UNSUPPORTED_FILE", "Only PNG, JPEG or WebP images are accepted");
    }

    private synchronized void ensure() throws Exception {
        if (ready) return;
        if (!minio.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        ready = true;
    }

    public String put(String key, byte[] data) {
        String type = detectType(data);
        try {
            ensure();
            minio.putObject(PutObjectArgs.builder().bucket(bucket).object(key).stream(new ByteArrayInputStream(data), data.length, -1).contentType(type).build());
            return type;
        } catch (ApiException e) { throw e;
        } catch (Exception e) { log.error("MinIO put failed: {}", e.getMessage()); throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Image storage is unavailable"); }
    }

    public byte[] get(String key) {
        try (InputStream in = minio.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) { return in.readAllBytes(); }
        catch (Exception e) { log.error("MinIO get failed: {}", e.getMessage()); throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Image storage is unavailable"); }
    }

    public void delete(String key) {
        try { minio.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build()); }
        catch (Exception e) { log.warn("MinIO delete failed for {}: {}", key, e.getMessage()); }
    }
}
