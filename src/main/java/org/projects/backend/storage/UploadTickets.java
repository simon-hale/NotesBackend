package org.projects.backend.storage;

import lombok.RequiredArgsConstructor;
import org.projects.backend.utils.JwtUtil;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class UploadTickets {
    private final SessionGuard guard;
    private final Disk disk;
    private final JdbcTemplate db;

    public record Target(int parent, String path, String name) {
        public static Target of(String parent, String path, String name) {
            if (path == null || path.length() > 1000) throw Disk.stale();
            return new Target(Disk.id(parent), path, Disk.name(name, false));
        }
    }

    public record Ticket(String stage, boolean overwrite) {}

    public Ticket issue(Target target, String previous) {
        return guard.write(s -> {
            if (!disk.path(s.uid(), target.parent()).equals(target.path())) throw Disk.stale();
            String stage = previous;
            if (stage == null || stage.isEmpty()) {
                stage = Disk.uniqueKey(s.uid(), true);
                db.update("""
                        INSERT INTO notes_upload(stage_key,user_id,token_version,parent_id,filename,path_ids,expires_at)
                        VALUES(?,?,?,?,?,?,DATE_ADD(NOW(6),INTERVAL 7 DAY))
                        """, stage, s.uid(), s.version(), target.parent(), target.name(), target.path());
            } else if (completed(s, target, stage)) {
                throw Disk.stale();
            }
            return new Ticket(stage, disk.named(s.uid(), target.parent(), target.name()) != null);
        });
    }

    // Must run after locking the user, including on retries. Never treat a missing ticket as a new one.
    public boolean completed(JwtUtil.Session s, Target target, String stage) {
        if (stage == null || !stage.matches("stage/" + s.uid() + "/[0-9a-f]{32}")) throw Disk.stale();
        var found = db.queryForList("""
                SELECT done FROM notes_upload WHERE stage_key=? AND user_id=? AND token_version=?
                  AND parent_id=? AND BINARY filename=BINARY ? AND path_ids=? AND expires_at>NOW(6) FOR UPDATE
                """, Integer.class, stage, s.uid(), s.version(), target.parent(), target.name(), target.path());
        if (found.isEmpty()) throw Disk.stale();
        return found.getFirst() == 1;
    }
}
