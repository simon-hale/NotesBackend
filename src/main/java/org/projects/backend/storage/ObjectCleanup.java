package org.projects.backend.storage;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@RequiredArgsConstructor
public class ObjectCleanup {
    private static final Logger log = LoggerFactory.getLogger(ObjectCleanup.class);
    private static final String ACCOUNT_UPLOADS = "@account-uploads/";
    private final JdbcTemplate db;
    private final ObjectsStore store;

    // A ticket may already have expired or been invalidated while its OSS data still exists.
    public static void enqueueDeletedUploads(JdbcTemplate db, int uid) {
        if (uid <= 0) throw new IllegalArgumentException("Invalid account id");
        String job = ACCOUNT_UPLOADS + uid;
        // Recheck after outstanding 15-minute STS grants expire, even if the first scan is empty.
        db.update("""
                INSERT INTO notes_gc(object_key,due_at)
                VALUES (?,NOW(6)),(?,DATE_ADD(NOW(6), INTERVAL 30 MINUTE))
                """, job, job);
    }

    // A lease also serves as retry backoff after an OSS or process failure.
    @Scheduled(fixedDelayString = "${notes.cleanup.delay-ms:30000}", initialDelay = 30000)
    public void sweep() {
        db.update("DELETE FROM notes_revoked WHERE expires_ms<? LIMIT 500", System.currentTimeMillis() - 300_000);
        db.update("DELETE FROM notes_upload WHERE expires_at<NOW(6) LIMIT 500");
        for (long id : db.queryForList("SELECT id FROM notes_gc WHERE due_at<=NOW(6) ORDER BY due_at LIMIT 64", Long.class)) {
            if (db.update("""
                    UPDATE notes_gc SET due_at=DATE_ADD(NOW(6), INTERVAL 5 MINUTE), attempts=attempts+1
                    WHERE id=? AND due_at<=NOW(6)
                    """, id) != 1) continue;
            var keys = db.queryForList("SELECT object_key FROM notes_gc WHERE id=?", String.class, id);
            if (keys.isEmpty()) continue;
            String key = keys.getFirst();
            boolean accountUploads = key.startsWith(ACCOUNT_UPLOADS);
            if (!accountUploads && referenced(key)) {
                log.error("Refused to delete referenced object for cleanup task {}", id);
                continue;
            }
            try {
                if (accountUploads) {
                    if (!cleanDeletedUploads(key)) {
                        db.update("UPDATE notes_gc SET due_at=DATE_ADD(NOW(6), INTERVAL 30 SECOND) WHERE id=?", id);
                        continue;
                    }
                } else {
                    store.delete(key);
                }
                db.update("DELETE FROM notes_gc WHERE id=?", id);
            } catch (RuntimeException failure) {
                log.warn("Object cleanup will retry task {} ({})", id, failure.getClass().getSimpleName());
            }
        }
    }

    private boolean cleanDeletedUploads(String job) {
        String value = job.substring(ACCOUNT_UPLOADS.length());
        if (!value.matches("[1-9][0-9]{0,9}")) throw new IllegalArgumentException("Invalid cleanup job");
        int uid = Integer.parseInt(value);
        if (!db.queryForList("SELECT 1 FROM `user` WHERE id=?", Integer.class, uid).isEmpty()
                || !db.queryForList("SELECT 1 FROM notes_upload WHERE user_id=? LIMIT 1", Integer.class, uid).isEmpty()) {
            throw new IllegalStateException("Account or upload still exists");
        }

        boolean uploadsEmpty = store.abortDeletedUploads(uid);
        var keys = store.listStagePage(uid);
        if (keys.stream().anyMatch(this::referenced)) throw new IllegalStateException("Stage object still referenced");
        keys.forEach(store::delete);
        return uploadsEmpty && keys.isEmpty();
    }

    private boolean referenced(String key) {
        return !db.queryForList("""
                SELECT 1 FROM `file` WHERE CAST(UNHEX(SHA2(object_key,256)) AS BINARY(32))
                =CAST(UNHEX(SHA2(?,256)) AS BINARY(32)) LIMIT 1
                """, Integer.class, key).isEmpty();
    }
}
