package org.projects.backend.storage;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

// Exercise the actual SDK against a loopback HTTP fixture. No cloud credentials or external traffic.
class ObjectsStoreTest {
    private HttpServer http;
    private ObjectsStore store;
    private volatile long length = 42;
    private volatile String kind = "Normal";
    private final List<String> copies = new CopyOnWriteArrayList<>();
    private final List<String> ranges = new CopyOnWriteArrayList<>();
    private final List<URI> deletions = new CopyOnWriteArrayList<>();
    private volatile String directive;
    private volatile String noOverwrite;
    private volatile String contentType;
    private volatile boolean omitTime;

    @BeforeEach void open() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1",0), 0);
        http.createContext("/", this::respond);
        http.start();
        store = new ObjectsStore("test-bucket", ObjectsStore.client(
                "http://127.0.0.1:" + http.getAddress().getPort(), "oss-cn-shanghai", "fixture-id", "fixture-only"));
    }

    @AfterEach void close() {
        if (store != null) store.close();
        if (http != null) http.stop(0);
    }

    void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            var request = exchange.getRequestHeaders();
            String auth = request.getFirst("Authorization");
            if (auth == null || !auth.startsWith("OSS4-HMAC-SHA256 ") || !auth.contains("/cn-shanghai/oss/aliyun_v4_request")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            String query = String.valueOf(exchange.getRequestURI().getQuery());
            headers.set("x-oss-request-id","test");
            headers.set("ETag","\"A123\"");
            if ("HEAD".equals(exchange.getRequestMethod())) {
                if (!omitTime) headers.set("Last-Modified", exchange.getRequestURI().getPath().contains("/stage/")
                        ? "Mon, 01 Jun 2026 01:02:03 GMT" : "Tue, 02 Jun 2026 01:02:03 GMT");
                headers.set("Content-Length",Long.toString(length));
                headers.set("x-oss-object-type",kind);
                exchange.sendResponseHeaders(200,-1);
                return;
            }
            exchange.getRequestBody().readAllBytes();
            if ("DELETE".equals(exchange.getRequestMethod())) {
                deletions.add(exchange.getRequestURI());
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            String body;
            if (query.contains("uploads") || request.containsKey("x-oss-copy-source") && !query.contains("partNumber"))
                contentType = request.getFirst("Content-Type");
            if ("GET".equals(exchange.getRequestMethod()) && query.contains("uploads")) {
                String upload = query.contains("prefix=user/1/") ? """
                        <Upload><Key>user/1/笔记 +.txt</Key><UploadId>pending</UploadId>
                        <Initiated>2026-04-01T00:00:00.000Z</Initiated></Upload>
                        """ : "";
                body = "<ListMultipartUploadsResult><Bucket>test-bucket</Bucket><MaxUploads>32</MaxUploads>"
                        + "<IsTruncated>false</IsTruncated>" + upload + "</ListMultipartUploadsResult>";
            } else if ("GET".equals(exchange.getRequestMethod()) && query.contains("prefix=stage/1/")) {
                body = """
                        <ListBucketResult><Name>test-bucket</Name><MaxKeys>32</MaxKeys><IsTruncated>false</IsTruncated>
                        <Contents><Key>stage/1/0123456789abcdef0123456789abcdef</Key><Size>42</Size><ETag>"A123"</ETag>
                        <LastModified>2026-04-01T00:00:00.000Z</LastModified><Owner><ID>test</ID></Owner></Contents>
                        </ListBucketResult>
                        """;
            } else if (query.contains("uploads")) {
                body = "<InitiateMultipartUploadResult><Bucket>test-bucket</Bucket><Key>objects/1/t</Key>"
                        + "<UploadId>unit</UploadId></InitiateMultipartUploadResult>";
            } else if (request.containsKey("x-oss-copy-source")) {
                copies.add(request.getFirst("x-oss-copy-source-if-match"));
                String part = request.getFirst("x-oss-copy-source-range");
                if (part != null) ranges.add(part);
                directive = request.getFirst("x-oss-metadata-directive");
                noOverwrite = request.getFirst("x-oss-forbid-overwrite");
                String tag = part == null ? "CopyObjectResult" : "CopyPartResult";
                body = "<"+tag+"><LastModified>2026-04-01T00:00:00.000Z</LastModified><ETag>\"A123\"</ETag></"+tag+">";
            } else {
                noOverwrite = request.getFirst("x-oss-forbid-overwrite");
                body = "<CompleteMultipartUploadResult><Bucket>test-bucket</Bucket><Key>objects/1/t</Key>"
                        + "<ETag>\"A123\"</ETag></CompleteMultipartUploadResult>";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            headers.set("Content-Type","application/xml");
            exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Test void cleanupUsesUploadIdForPartsAndExactKeyForStagedObjects() {
        assertFalse(store.abortDeletedUploads(1));
        String key = "stage/1/0123456789abcdef0123456789abcdef";
        assertEquals(List.of(key), store.listStagePage(1));
        store.delete(key);
        assertEquals(2, deletions.size());
        assertTrue(deletions.getFirst().getPath().endsWith("/user/1/笔记 +.txt"));
        assertEquals("uploadId=pending", deletions.getFirst().getQuery());
        assertTrue(deletions.getLast().getPath().endsWith("/" + key));
        assertNull(deletions.getLast().getQuery());
    }

    @Test void smallAndEmptyObjects() {
        var time=store.publish("stage/1/s", "objects/1/t");
        assertEquals(LocalDateTime.ofInstant(Instant.parse("2026-06-01T01:02:03Z"), ZoneId.systemDefault()), time);
        assertEquals("application/octet-stream", contentType);
        assertEquals("REPLACE", directive);
        assertEquals("true", noOverwrite);
        assertTrue(copies.getFirst().contains("A123"));
        length=0;
        store.publish("stage/1/e","objects/1/u");
        assertEquals(2,copies.size());
    }

    @Test void multipartRangesAndConditions() {
        length=(256L<<20)+7;
        kind="Multipart";
        store.publish("stage/1/s","objects/1/t");
        assertEquals("application/octet-stream", contentType);
        assertEquals(List.of("bytes=0-268435455","bytes=268435456-268435462"), ranges);
        assertTrue(copies.stream().allMatch(h -> h!=null && h.contains("A123")));
        assertEquals("true", noOverwrite);
    }

    @Test void missingUploadTimeDoesNotPublish() {
        omitTime = true;
        assertThrows(IllegalStateException.class, () -> store.publish("stage/1/s","objects/1/t"));
        assertTrue(copies.isEmpty());
    }

    @Test void rejectsOtherObjectTypes() {
        kind="Symlink";
        assertThrows(Disk.Rejected.class, () -> store.publish("stage/1/s","objects/1/t"));
        assertTrue(copies.isEmpty());
    }

    @Test void requiresOssRegionInsteadOfStsRegion() {
        assertThrows(IllegalArgumentException.class,
                () -> ObjectsStore.client("https://example.invalid", "cn-shanghai", "fixture-id", "fixture-only"));
    }

    @Test void signedFilename() {
        var url=store.download(new Disk.Entry(1,1,"中文 1+.md","objects/1/t","md"));
        String decoded=URLDecoder.decode(url, StandardCharsets.UTF_8);
        assertTrue(decoded.contains("x-oss-signature-version=OSS4-HMAC-SHA256"));
        assertTrue(decoded.contains("/cn-shanghai/oss/aliyun_v4_request"));
        assertTrue(decoded.contains("x-oss-expires=180") || decoded.contains("x-oss-expires=179"));
        assertFalse(decoded.contains("response-content-type="));
        assertTrue(decoded.contains("response-content-disposition=attachment; filename*=UTF-8''"));
        assertTrue(decoded.contains("%20") && decoded.contains("%2B"));
        assertTrue(decoded.contains("response-cache-control=private, no-store"));
    }
}
