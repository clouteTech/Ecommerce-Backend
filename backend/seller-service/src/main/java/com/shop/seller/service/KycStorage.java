package com.shop.seller.service;

import com.shop.common.web.ApiException;
import com.shop.seller.config.AppProps;
import io.minio.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

/** Private MinIO bucket for KYC documents. Content type is decided by the file's magic bytes, never by the client. */
@Service
public class KycStorage {
    private static final Logger log = LoggerFactory.getLogger(KycStorage.class);
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    private final MinioClient minio;
    private final String bucket;
    private volatile boolean ready;

    public KycStorage(MinioClient minio, AppProps props) { this.minio = minio; this.bucket = props.kycBucket(); }

    /** Returns the detected media type or throws 400 when the content is not PDF/PNG/JPEG. */
    public static String detectType(byte[] b) {
        if (b.length > 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F') return "application/pdf";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        throw ApiException.badRequest("UNSUPPORTED_FILE", "Only PDF, PNG or JPEG files are accepted");
    }

    private synchronized void ensureBucket() throws Exception {
        if (ready) return;
        if (!minio.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        ready = true;
    }

    public void put(String key, byte[] data) {
        String type = detectType(data);
        try {
            ensureBucket();
            minio.putObject(PutObjectArgs.builder().bucket(bucket).object(key).stream(new ByteArrayInputStream(data), data.length, -1).contentType(type).build());
        } catch (ApiException e) { throw e;
        } catch (Exception e) { log.error("MinIO put failed: {}", e.getMessage()); throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Document storage is unavailable"); }
    }

    public byte[] get(String key) {
        try (InputStream in = minio.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) { return in.readAllBytes(); }
        catch (Exception e) { log.error("MinIO get failed: {}", e.getMessage()); throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Document storage is unavailable"); }
    }

    public void delete(String key) {
        try { minio.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build()); }
        catch (Exception e) { log.warn("MinIO delete failed for {}: {}", key, e.getMessage()); }
    }
}
