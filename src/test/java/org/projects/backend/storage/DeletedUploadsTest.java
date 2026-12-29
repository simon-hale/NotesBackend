package org.projects.backend.storage;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeletedUploadsTest {
    private static final String KEY = "stage/1/" + "a".repeat(32);
    private static final String JOB = "@account-uploads/1";
    private final OSS client = mock(OSS.class);
    private final ObjectsStore store = new ObjectsStore("test-bucket", client);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectCleanup cleanup = new ObjectCleanup(db, store);

    private void queue(String job) {
        when(db.queryForList(startsWith("SELECT id FROM notes_gc"), eq(Long.class))).thenReturn(List.of(9L));
        when(db.update(contains("attempts=attempts+1"), eq(9L))).thenReturn(1);
        when(db.queryForList(startsWith("SELECT object_key FROM notes_gc"), eq(String.class), eq(9L)))
                .thenReturn(List.of(job));
    }

    private static ObjectListing objects(String... keys) {
        var page = new ObjectListing();
        for (String key : keys) {
            var item = new OSSObjectSummary();
            item.setKey(key);
            page.addObjectSummary(item);
        }
        return page;
    }

    private static MultipartUploadListing uploads(String key, String... ids) {
        var page = new MultipartUploadListing();
        for (String id : ids) {
            var upload = new MultipartUpload();
            upload.setKey(key);
            upload.setUploadId(id);
            page.addMultipartUpload(upload);
        }
        return page;
    }

    @Test void abortsEachUploadButOnlyDeletesGeneratedStageObjects() {
        queue(JOB);
        when(client.listMultipartUploads(any(ListMultipartUploadsRequest.class))).thenAnswer(call -> {
            var req = call.getArgument(0, ListMultipartUploadsRequest.class);
            assertEquals("test-bucket", req.getBucketName());
            assertEquals(32, req.getMaxUploads());
            return uploads(req.getPrefix() + "part", "first", "second");
        });
        when(client.listObjects(any(ListObjectsRequest.class)))
                .thenReturn(objects(KEY, "stage/1/", "stage/1/keep", KEY + "/child"));
        cleanup.sweep();
        for (String prefix : List.of("stage/1/", "objects/1/", "user/1/")) {
            for (String id : List.of("first", "second")) {
                verify(client).abortMultipartUpload(argThat(r -> (prefix + "part").equals(r.getKey())
                        && id.equals(r.getUploadId()) && "test-bucket".equals(r.getBucketName())));
            }
        }
        verify(client).listObjects(argThat((ListObjectsRequest r) ->
                "stage/1/".equals(r.getPrefix()) && r.getMaxKeys() == 32));
        verify(client).deleteObject("test-bucket", KEY);
        verify(client, times(1)).deleteObject(anyString(), anyString());
        verify(db).update(contains("INTERVAL 30 SECOND"), eq(9L));
        verify(db, never()).update("DELETE FROM notes_gc WHERE id=?", 9L);
    }

    @Test void skipsUnrelatedPagesAndWaitsForAnEmptyScan() {
        queue(JOB);
        var first = objects("stage/1/");
        first.setTruncated(true);
        first.setNextMarker("stage/1/");
        var parts = uploads(KEY, "one");
        parts.setTruncated(true);
        when(client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenReturn(parts, new MultipartUploadListing());
        when(client.listObjects(any(ListObjectsRequest.class))).thenReturn(first, objects(KEY), objects());
        cleanup.sweep();
        verify(client).deleteObject("test-bucket", KEY);
        verify(db, never()).update("DELETE FROM notes_gc WHERE id=?", 9L);
        cleanup.sweep();
        verify(db).update("DELETE FROM notes_gc WHERE id=?", 9L);
    }

    @Test void rejectsWrongOwnersMissingUploadIdsAndBrokenPagination() {
        when(client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenReturn(uploads("stage/10/part", "other"), uploads(KEY, " "));
        var broken = objects("stage/1/");
        broken.setTruncated(true);
        when(client.listObjects(any(ListObjectsRequest.class))).thenReturn(objects("stage/10/" + "a".repeat(32)), broken);
        assertThrows(IllegalArgumentException.class, () -> store.abortDeletedUploads(0));
        assertThrows(IllegalStateException.class, () -> store.abortDeletedUploads(1));
        assertThrows(IllegalStateException.class, () -> store.abortDeletedUploads(1));
        assertThrows(IllegalStateException.class, () -> store.listStagePage(1));
        assertThrows(IllegalStateException.class, () -> store.listStagePage(1));
        verify(client, never()).abortMultipartUpload(any());
        verify(client, never()).deleteObject(anyString(), anyString());
    }

    @Test void concurrentCompletionIsHarmlessButPermissionFailuresRetry() {
        queue(JOB);
        when(client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenReturn(uploads(KEY, "one"), new MultipartUploadListing(), new MultipartUploadListing(), uploads(KEY, "two"));
        when(client.listObjects(any(ListObjectsRequest.class))).thenReturn(objects(KEY));
        var gone = mock(OSSException.class);
        when(gone.getErrorCode()).thenReturn("NoSuchUpload");
        var denied = mock(OSSException.class);
        when(denied.getErrorCode()).thenReturn("AccessDenied");
        doThrow(gone).doThrow(denied).when(client).abortMultipartUpload(any());
        cleanup.sweep();
        verify(client).deleteObject("test-bucket", KEY);
        cleanup.sweep();
        verify(db, times(1)).update(contains("INTERVAL 30 SECOND"), eq(9L));
        verify(db, never()).update("DELETE FROM notes_gc WHERE id=?", 9L);
    }

    @Test void blocksMalformedJobsLiveAccountsAndPendingTickets() {
        for (String value : List.of("0", "-1", "01", "1/", "2147483648")) {
            queue("@account-uploads/" + value);
            cleanup.sweep();
        }
        queue(JOB);
        when(db.queryForList(contains("FROM `user`"), eq(Integer.class), eq(1)))
                .thenReturn(List.of(1)).thenReturn(List.of());
        when(db.queryForList(contains("FROM notes_upload"), eq(Integer.class), eq(1))).thenReturn(List.of(1));
        cleanup.sweep();
        cleanup.sweep();
        verifyNoInteractions(client);
        verify(db, never()).update("DELETE FROM notes_gc WHERE id=?", 9L);
    }

    @Test void referencedStageObjectsAreProtectedLikePermanentObjects() {
        queue(JOB);
        when(client.listMultipartUploads(any(ListMultipartUploadsRequest.class))).thenReturn(new MultipartUploadListing());
        when(client.listObjects(any(ListObjectsRequest.class))).thenReturn(objects(KEY));
        when(db.queryForList(contains("FROM `file`"), eq(Integer.class), eq(KEY))).thenReturn(List.of(1));
        cleanup.sweep();
        verify(client, never()).deleteObject(anyString(), anyString());
        verify(db, never()).update("DELETE FROM notes_gc WHERE id=?", 9L);
    }
}
