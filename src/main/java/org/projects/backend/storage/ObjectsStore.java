package org.projects.backend.storage;

import com.aliyun.oss.ClientBuilderConfiguration;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import com.aliyun.oss.common.comm.SignVersion;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.*;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Component
public class ObjectsStore {
    private final OSS client;
    private final String bucket;
    private static final long PART = 256L << 20;
    private static final int CLEANUP_BATCH = 32;

    @Autowired
    public ObjectsStore(@Value("${aliyun.oss.bucket}") String bucket, @Value("${aliyun.oss.region}") String region,
                        @Value("${aliyun.oss.domain}") String domain, @Value("${aliyun.access-key-id}") String id,
                        @Value("${aliyun.access-key-secret}") String secret) {
        this(bucket, client("https://" + region + domain, region, id, secret));
    }

    // Ticket region includes the endpoint prefix. V4 signs the bare OSS region, independent of STS.
    static OSS client(String endpoint, String region, String id, String secret) {
        if (!region.matches("oss-[a-z0-9]+(?:-[a-z0-9]+)*")) {
            throw new IllegalArgumentException("Expected aliyun.oss.region like oss-cn-shanghai");
        }
        var config = new ClientBuilderConfiguration();
        config.setSignatureVersion(SignVersion.V4);
        return OSSClientBuilder.create()
                .endpoint(endpoint)
                .credentialsProvider(new DefaultCredentialProvider(id, secret))
                .region(region.substring(4))
                .clientConfiguration(config)
                .build();
    }

    ObjectsStore(String bucket, OSS client) {
        this.bucket = bucket;
        this.client = client;
    }

    @PreDestroy
    public void close() { client.shutdown(); }

    public void delete(String key) { client.deleteObject(bucket, key); }

    // Completed permanent objects are retired only by their exact database keys.
    public boolean abortDeletedUploads(int uid) {
        if (uid <= 0) throw new IllegalArgumentException("Invalid account id");
        boolean stageEmpty = abortUploadPage("stage/" + uid + "/");
        boolean copiesEmpty = abortUploadPage("objects/" + uid + "/");
        boolean legacyEmpty = abortUploadPage("user/" + uid + "/");
        return stageEmpty && copiesEmpty && legacyEmpty;
    }

    // Mutating the listing can invalidate pagination. Revisit the first page until it is empty.
    private boolean abortUploadPage(String prefix) {
        var request = new ListMultipartUploadsRequest(bucket);
        request.setPrefix(prefix);
        request.setMaxUploads(CLEANUP_BATCH);
        var page = client.listMultipartUploads(request);
        for (var upload : page.getMultipartUploads()) {
            String key = upload.getKey();
            requirePrefix(key, prefix);
            String id = upload.getUploadId();
            if (id == null || id.isBlank()) throw new IllegalStateException("Missing multipart upload id");
            try {
                client.abortMultipartUpload(new AbortMultipartUploadRequest(bucket, key, id));
            } catch (OSSException ex) {
                // Completion or cancellation can race the listing.
                if (!"NoSuchUpload".equals(ex.getErrorCode())) throw ex;
            }
        }
        return !page.isTruncated() && page.getMultipartUploads().isEmpty();
    }

    public List<String> listStagePage(int uid) {
        if (uid <= 0) throw new IllegalArgumentException("Invalid account id");
        String prefix = "stage/" + uid + "/";
        var request = new ListObjectsRequest(bucket).withPrefix(prefix).withMaxKeys(CLEANUP_BATCH);
        var keys = new ArrayList<String>();
        while (true) {
            var page = client.listObjects(request);
            for (var item : page.getObjectSummaries()) {
                String key = item.getKey();
                requirePrefix(key, prefix);
                if (key.substring(prefix.length()).matches("[0-9a-f]{32}")) keys.add(key);
            }
            if (!keys.isEmpty() || !page.isTruncated()) return keys;
            // Skip pages containing only unrelated keys, such as console directory markers.
            String next = page.getNextMarker();
            if (next == null || next.isBlank() || next.equals(request.getMarker()))
                throw new IllegalStateException("Missing OSS continuation marker");
            request.setMarker(next);
        }
    }

    private static void requirePrefix(String key, String prefix) {
        if (key == null || !key.startsWith(prefix))
            throw new IllegalStateException("OSS returned a key outside the requested prefix");
    }

    public String download(Disk.Entry entry) {
        var request = new GeneratePresignedUrlRequest(bucket, entry.key());
        request.setExpiration(new Date(System.currentTimeMillis() + 180_000));
        var headers = new ResponseHeaderOverrides();
        String name = URLEncoder.encode(entry.name(), StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A");
        headers.setContentDisposition("attachment; filename*=UTF-8''" + name);
        headers.setCacheControl("private, no-store");
        request.setResponseHeaders(headers);
        return client.generatePresignedUrl(request).toExternalForm();
    }

    // HEAD also protects legacy objects before signing a URL.
    public ObjectMetadata regular(String key) {
        ObjectMetadata meta = client.getObjectMetadata(bucket, key);
        if (meta.getContentLength() < 0 || meta.getETag() == null || meta.getETag().isBlank()
                || !("Normal".equalsIgnoreCase(meta.getObjectType()) || "Multipart".equalsIgnoreCase(meta.getObjectType())))
            throw Disk.missing();
        return meta;
    }

    // A fresh, server-only target for every attempt. Never copy client-supplied response headers.
    public LocalDateTime publish(String stage, String destination) {
        ObjectMetadata source = regular(stage);
        // Preserve the upload time even if registration was delayed or retried.
        Date uploaded = source.getLastModified();
        if (uploaded == null) throw new IllegalStateException("Missing OSS Last-Modified");
        long size = source.getContentLength();
        var meta = new ObjectMetadata();
        meta.setContentType("application/octet-stream");
        meta.setCacheControl("private, no-store");
        var match = List.of(source.getETag());
        if (size <= PART) {
            var copy = new CopyObjectRequest(bucket, stage, bucket, destination);
            copy.setNewObjectMetadata(meta);
            copy.setMatchingETagConstraints(match);
            copy.addHeader("x-oss-forbid-overwrite", "true");
            client.copyObject(copy);
        } else {
            copyParts(stage, destination, size, match, meta);
        }
        if (regular(destination).getContentLength() != size)
            throw new IllegalStateException("Incomplete copy");
        return LocalDateTime.ofInstant(uploaded.toInstant(), ZoneId.systemDefault()).withNano(0);
    }

    private void copyParts(String stage, String destination, long size, List<String> match, ObjectMetadata meta) {
        long step = Math.max(PART, (size + 9999) / 10000);
        String upload = client.initiateMultipartUpload(
                new InitiateMultipartUploadRequest(bucket, destination, meta)).getUploadId();
        try {
            var parts = new ArrayList<PartETag>();
            for (long offset = 0; offset < size; offset += step) {
                var part = new UploadPartCopyRequest();
                part.setSourceBucketName(bucket);
                part.setSourceKey(stage);
                part.setBucketName(bucket);
                part.setKey(destination);
                part.setUploadId(upload);
                part.setBeginIndex(offset);
                part.setPartNumber(parts.size() + 1);
                part.setPartSize(Math.min(step, size - offset));
                part.setMatchingETagConstraints(match);
                parts.add(client.uploadPartCopy(part).getPartETag());
            }
            var complete = new CompleteMultipartUploadRequest(bucket, destination, upload, parts);
            complete.addHeader("x-oss-forbid-overwrite", "true");
            client.completeMultipartUpload(complete);
        } catch (RuntimeException failure) {
            try { client.abortMultipartUpload(new AbortMultipartUploadRequest(bucket, destination, upload)); }
            catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
}
