package com.datapulse.ai.infrastructure.adapter;

import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.domain.StorageProvider;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class MinioStorageAdapter implements ObjectStoragePort {

    private static final Logger log = LoggerFactory.getLogger(MinioStorageAdapter.class);
    private static final int BUFFER_SIZE = 65536; // 64 KB streaming buffer

    private final S3Client s3Client;
    private final String endpoint;

    public MinioStorageAdapter(S3Client s3Client, String endpoint) {
        this.s3Client = s3Client;
        this.endpoint = endpoint;
    }

    @Override
    public StorageObject uploadFile(String bucket, String objectKey, InputStream stream, String contentType, long size) {
        Path tempDir = getTempDirectory(bucket);
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(tempDir, "upload-", ".tmp");
        } catch (Exception ex) {
            try {
                tempFile = Files.createTempFile("datapulse-upload-", ".tmp");
            } catch (Exception e) {
                throw new RuntimeException("Failed to allocate temporary storage spool file", e);
            }
        }

        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long totalBytes = 0;
            try (OutputStream out = Files.newOutputStream(tempFile)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int bytesRead;
                while ((bytesRead = stream.read(buffer)) != -1) {
                    md.update(buffer, 0, bytesRead);
                    out.write(buffer, 0, bytesRead);
                    totalBytes += bytesRead;
                }
            }

            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            String checksum = sb.toString();

            // 1. Attempt upload to MinIO / S3 first
            if (s3Client != null) {
                try {
                    try {
                        s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
                    } catch (Exception ex) {
                        s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
                    }

                    PutObjectRequest request = PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(objectKey)
                            .contentType(contentType != null ? contentType : "application/octet-stream")
                            .build();

                    PutObjectResponse response = s3Client.putObject(request, RequestBody.fromFile(tempFile));

                    String uri = (endpoint != null && !endpoint.isBlank())
                            ? endpoint + "/" + bucket + "/" + objectKey
                            : "http://localhost:9000/" + bucket + "/" + objectKey;

                    return new StorageObject(
                            bucket,
                            objectKey,
                            uri,
                            response.eTag(),
                            totalBytes,
                            contentType,
                            checksum,
                            StorageProvider.MINIO
                    );
                } catch (Exception minioException) {
                    log.warn("MinIO service at {} is unavailable ({}). Falling back to local filesystem storage for object '{}'.",
                            endpoint, minioException.getMessage(), objectKey);
                }
            }

            // 2. Local filesystem storage fallback
            try {
                Path targetPath = resolveLocalPath(bucket, objectKey);
                Files.createDirectories(targetPath.getParent());

                try {
                    Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception moveEx) {
                    Files.copy(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
                    Files.deleteIfExists(tempFile);
                }

                String localUri = targetPath.toUri().toString();
                String etag = "local-" + UUID.randomUUID().toString().substring(0, 8);

                return new StorageObject(
                        bucket,
                        objectKey,
                        localUri,
                        etag,
                        totalBytes,
                        contentType,
                        checksum,
                        StorageProvider.MINIO
                );
            } catch (Exception localEx) {
                log.error("Failed to store file to local filesystem fallback", localEx);
                throw new RuntimeException("Failed to upload file to storage", localEx);
            }

        } catch (Exception ex) {
            throw (ex instanceof RuntimeException ? (RuntimeException) ex : new RuntimeException("Failed to upload file", ex));
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public InputStream openStream(StorageObject storageObject) {
        if (storageObject == null) {
            throw new ResourceNotFoundException("StorageObject cannot be null");
        }
        return openStreamInternal(storageObject.bucket(), storageObject.objectKey(), storageObject.uri());
    }

    @Override
    public InputStream openStream(String bucket, String objectKey) {
        if (bucket == null || objectKey == null) {
            throw new ResourceNotFoundException("Bucket and objectKey cannot be null");
        }
        return openStreamInternal(bucket, objectKey, null);
    }

    @Override
    public void delete(StorageObject storageObject) {
        if (storageObject == null) {
            return;
        }
        String bucket = storageObject.bucket();
        String objectKey = storageObject.objectKey();

        // S3/MinIO is best-effort: the object may only exist in the local fallback.
        if (s3Client != null && bucket != null && objectKey != null) {
            try {
                s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(objectKey).build());
            } catch (Exception ex) {
                log.debug("MinIO deleteObject unavailable for bucket='{}', key='{}': {}", bucket, objectKey, ex.getMessage());
            }
        }

        // Local fallback: honour the stored file:// URI, then the resolved candidate path.
        try {
            if (storageObject.uri() != null && storageObject.uri().startsWith("file:")) {
                Files.deleteIfExists(Paths.get(URI.create(storageObject.uri())));
            }
            if (bucket != null && objectKey != null) {
                Files.deleteIfExists(resolveLocalPath(bucket, objectKey));
            }
        } catch (Exception ex) {
            throw new RuntimeException("Failed to delete local storage object " + bucket + "/" + objectKey, ex);
        }
    }

    private InputStream openStreamInternal(String bucket, String objectKey, String uri) {
        // 1. If uri points to an accessible local file, open it directly
        if (uri != null && uri.startsWith("file:")) {
            try {
                Path p = Paths.get(URI.create(uri));
                if (Files.exists(p) && Files.isRegularFile(p)) {
                    return Files.newInputStream(p);
                }
            } catch (Exception ex) {
                log.debug("Could not open URI as local file: {}", uri);
            }
        }

        // 2. If MinIO S3 is available, try retrieving via S3 GetObject
        if (s3Client != null && bucket != null && objectKey != null) {
            try {
                GetObjectRequest getReq = GetObjectRequest.builder()
                        .bucket(bucket)
                        .key(objectKey)
                        .build();
                return s3Client.getObject(getReq);
            } catch (Exception ex) {
                log.debug("MinIO getObject unavailable for bucket='{}', key='{}': {}", bucket, objectKey, ex.getMessage());
            }
        }

        // 3. Fallback to candidate local paths
        if (bucket != null && objectKey != null) {
            Path localPath = resolveLocalPath(bucket, objectKey);
            if (Files.exists(localPath) && Files.isRegularFile(localPath)) {
                try {
                    return Files.newInputStream(localPath);
                } catch (Exception ex) {
                    throw new RuntimeException("Failed to open local storage stream for: " + localPath, ex);
                }
            }
        }

        // 4. Object could not be found anywhere
        throw new ResourceNotFoundException("StorageObject", (bucket != null ? bucket : "") + "/" + (objectKey != null ? objectKey : ""));
    }

    private Path getPrimaryBasePath(String bucket) {
        String configuredStorage = System.getProperty("datapulse.storage.path");
        if (configuredStorage != null && !configuredStorage.isBlank()) {
            return Paths.get(configuredStorage, bucket);
        }
        return Paths.get(System.getProperty("user.dir"), ".data", "storage", bucket);
    }

    private Path getTempDirectory(String bucket) {
        try {
            Path base = getPrimaryBasePath(bucket);
            Path tempDir = base.resolve(".tmp");
            Files.createDirectories(tempDir);
            return tempDir;
        } catch (Exception e) {
            Path fallbackTemp = Paths.get(System.getProperty("java.io.tmpdir"), "datapulse-tmp");
            try {
                Files.createDirectories(fallbackTemp);
                return fallbackTemp;
            } catch (Exception ignored) {
                return Paths.get(System.getProperty("java.io.tmpdir"));
            }
        }
    }

    public Path resolveLocalPath(String bucket, String objectKey) {
        String configuredStorage = System.getProperty("datapulse.storage.path");
        List<Path> candidates = new ArrayList<>();
        if (configuredStorage != null && !configuredStorage.isBlank()) {
            candidates.add(Paths.get(configuredStorage, bucket, objectKey));
        }
        candidates.add(Paths.get(System.getProperty("user.dir"), ".data", "storage", bucket, objectKey));
        candidates.add(Paths.get(System.getProperty("user.dir"), "data-pulse-api", ".data", "storage", bucket, objectKey));
        candidates.add(Paths.get(System.getProperty("user.dir"), "backend", "data-pulse-api", ".data", "storage", bucket, objectKey));

        for (Path candidate : candidates) {
            if (Files.exists(candidate)) {
                return candidate.normalize();
            }
        }

        if (configuredStorage != null && !configuredStorage.isBlank()) {
            return Paths.get(configuredStorage, bucket, objectKey).normalize();
        }
        return Paths.get(System.getProperty("user.dir"), ".data", "storage", bucket, objectKey).normalize();
    }
}
