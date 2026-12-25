package com.aitoubiao.service;

import com.aitoubiao.config.AppProperties;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 文件对象存储：MinIO（默认）或本地目录；数据库 files.stored_path 保存对象 key。 */
@Service
public class StorageService {
    private final AppProperties props;
    private volatile MinioClient client;
    private volatile boolean bucketReady;

    public StorageService(AppProperties props) { this.props = props; }

    private boolean local() { return !"minio".equalsIgnoreCase(props.getStorage().getType()); }

    private MinioClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    AppProperties.Storage s = props.getStorage();
                    client = MinioClient.builder().endpoint(s.getEndpoint()).credentials(s.getAccessKey(), s.getSecretKey()).build();
                }
            }
        }
        return client;
    }

    private void ensureBucket() throws Exception {
        if (bucketReady) return;
        synchronized (this) {
            if (bucketReady) return;
            String bucket = props.getStorage().getBucket();
            MinioClient c = client();
            if (!c.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                c.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
            bucketReady = true;
        }
    }

    public String put(String key, InputStream in, long size, String contentType) {
        try {
            if (local()) {
                Path target = localPath(key);
                Files.createDirectories(target.getParent());
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                return key;
            }
            ensureBucket();
            client().putObject(PutObjectArgs.builder().bucket(props.getStorage().getBucket()).object(key)
                    .stream(in, size, -1).contentType(contentType == null ? "application/octet-stream" : contentType).build());
            return key;
        } catch (Exception e) {
            throw new IllegalStateException("保存文件失败：" + e.getMessage(), e);
        }
    }

    public InputStream get(String key) {
        try {
            if (local()) {
                Path p = localPath(key);
                if (!Files.exists(p)) return null;
                return Files.newInputStream(p);
            }
            return client().getObject(GetObjectArgs.builder().bucket(props.getStorage().getBucket()).object(key).build());
        } catch (Exception e) {
            return null;
        }
    }

    public boolean exists(String key) {
        if (key == null || key.isBlank()) return false;
        if (local()) return Files.exists(localPath(key));
        try (InputStream in = get(key)) { return in != null; } catch (Exception e) { return false; }
    }

    public void delete(String key) {
        try {
            if (key == null || key.isBlank()) return;
            if (local()) Files.deleteIfExists(localPath(key));
            else client().removeObject(RemoveObjectArgs.builder().bucket(props.getStorage().getBucket()).object(key).build());
        } catch (Exception ignored) { }
    }

    /** 供本地解析器使用：把对象落到临时文件，返回其路径（调用方不负责清理时用临时目录）。 */
    public Path toLocalFile(String key, String filename) {
        try {
            if (local()) return localPath(key);
            InputStream in = get(key);
            if (in == null) throw new IllegalStateException("文件已丢失");
            Path dir = Path.of(props.getDataDir(), "tmp");
            Files.createDirectories(dir);
            String suffix = filename != null && filename.contains(".") ? filename.substring(filename.lastIndexOf('.')) : ".bin";
            Path p = Files.createTempFile(dir, "parse-", suffix);
            try (InputStream src = in) { Files.copy(src, p, StandardCopyOption.REPLACE_EXISTING); }
            return p;
        } catch (Exception e) {
            throw new IllegalStateException("读取文件失败：" + e.getMessage(), e);
        }
    }

    public Path localPath(String key) {
        return Path.of(props.getStorage().getLocalDir()).resolve(key).normalize();
    }
}
