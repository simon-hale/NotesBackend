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
    private final JdbcTemplate db;
    private final ObjectsStore store;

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
            if (!db.queryForList("""
                    SELECT 1 FROM `file` WHERE CAST(UNHEX(SHA2(object_key,256)) AS BINARY(32))
                    =CAST(UNHEX(SHA2(?,256)) AS BINARY(32)) LIMIT 1
                    """, Integer.class, key).isEmpty()) {
                log.error("Refused to delete referenced object for cleanup task {}", id);
                continue;
            }
            try {
                store.delete(key);
                db.update("DELETE FROM notes_gc WHERE id=?", id);
            } catch (RuntimeException failure) {
                log.warn("Object cleanup will retry task {} ({})", id, failure.getClass().getSimpleName());
            }
        }
    }
}
