package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.storage.DirectoryPaths;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class FileLibraryService {
    private static final int BATCH = 200;
    private final JdbcTemplate db;
    private final Disk disk;
    private final DirectoryPaths paths;
    private final SessionGuard guard;
    private final AccessTokenExtractor identity;

    public JSONObject trash(String id, String revision) {
        return trash(Map.of(Disk.id(id), Disk.revisionNumber(revision)));
    }

    // The form carries id:revision pairs. Keep revisions as decimal strings on both clients.
    public JSONObject trashBatch(String items) {
        if (items == null || items.length() > BATCH * 31) throw invalidBatch();
        var expected = new HashMap<Integer, Long>();
        for (String pair : items.split(",", -1)) {
            int colon = pair.indexOf(':');
            if (colon < 1 || colon > 10 || expected.size() == BATCH) throw invalidBatch();
            int id = Disk.id(pair.substring(0, colon));
            if (expected.put(id, Disk.revisionNumber(pair.substring(colon + 1))) != null) throw invalidBatch();
        }
        return trash(expected);
    }

    private Disk.Rejected invalidBatch() {
        return new Disk.Rejected("请选择 1 至 200 个不重复的文件。", "Select 1 to 200 distinct files.");
    }

    private record Target(int id, int parent, String name) {}

    private JSONObject trash(Map<Integer, Long> expected) {
        return guard.write(s -> {
            int uid = s.uid();
            var args = new ArrayList<>(expected.keySet());
            args.add(uid);
            String slots = String.join(",", Collections.nCopies(expected.size(), "?"));
            var files = db.query("""
                    SELECT id,parent_id,name,revision,object_key FROM `file`
                    WHERE id IN (%s) AND user_id=? AND parent_id IS NOT NULL
                    """.formatted(slots), (r, i) -> {
                var file = new Target(r.getInt(1), r.getInt(2), r.getString(3));
                if (expected.get(file.id()) != r.getLong(4)) throw Disk.changedFile();
                Disk.checkKey(uid, r.getString(5));
                return file;
            }, args.toArray());
            if (files.size() != expected.size()) throw Disk.changedFile();
            var folders = files.stream().collect(Collectors.groupingBy(Target::parent));
            var routes = paths.routes(uid, folders.keySet());
            for (var folder : folders.entrySet()) {
                int parent = folder.getKey();
                var route = routes.get(parent);
                var group = folder.getValue();
                var params = new ArrayList<Object>();
                params.add(route.ids());
                params.add(route.snapshot());
                params.add(uid);
                params.add(parent);
                for (var file : group) {
                    params.add(file.id());
                    params.add(expected.get(file.id()));
                }
                String versions = String.join(",", Collections.nCopies(group.size(), "(?,?)"));
                int changed = db.update("""
                        UPDATE `file` SET parent_id=NULL, string_of_path=?, trash_path=?,
                            trashed_at=NOW(6), revision=revision+1
                        WHERE user_id=? AND parent_id=? AND (id,revision) IN (%s)
                        """.formatted(versions), params.toArray());
                if (changed != group.size()) throw Disk.changedFile();
                disk.invalidate(uid, parent, group.stream().map(Target::name).toList());
            }
            return Disk.ok();
        });
    }

    // Confirm the exact set, including items beyond the first page and files trashed a second time.
    private record Snapshot(int count, String token) {}

    private Snapshot snapshot(int uid) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        var buffer = ByteBuffer.allocate(Integer.BYTES + Long.BYTES);
        int count = 0, last = 0;
        while (true) {
            var ids = db.query("""
                    SELECT id,revision,object_key FROM `file` WHERE user_id=? AND parent_id IS NULL
                    AND id>? ORDER BY id LIMIT ?
                    """, (r, i) -> {
                Disk.checkKey(uid, r.getString(3));
                int id = r.getInt(1);
                digest.update(buffer.clear().putInt(id).putLong(r.getLong(2)).array());
                return id;
            }, uid, last, BATCH);
            count += ids.size();
            if (ids.size() < BATCH) break;
            last = ids.getLast();
        }
        return new Snapshot(count, HexFormat.of().formatHex(digest.digest()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JSONObject trashSummary() {
        var summary = snapshot(identity.getCurrentUserId());
        var result = Disk.ok();
        result.put("count", summary.count());
        result.put("snapshot", summary.token());
        return result;
    }

    public JSONObject applyToTrash(String token, boolean purge) {
        if (token == null || token.length() != 64 || !token.chars().allMatch(HexFormat::isHexDigit))
            throw new Disk.Rejected("回收站确认信息无效，请重新确认。", "Invalid Trash confirmation. Confirm again.");
        return guard.write(s -> {
            int uid = s.uid();
            var summary = snapshot(uid);
            if (summary.count() == 0 || !summary.token().equals(token))
                throw new Disk.Rejected("回收站内容已变更，请重新确认。", "Trash has changed. Confirm again.");
            if (purge) {
                int queued = db.update("""
                        INSERT INTO notes_gc(object_key,due_at)
                        SELECT object_key,NOW(6) FROM `file` WHERE user_id=? AND parent_id IS NULL
                        """, uid);
                int removed = db.update("DELETE FROM `file` WHERE user_id=? AND parent_id IS NULL", uid);
                if (queued != summary.count() || removed != queued) throw Disk.changedFile();
            } else {
                restoreAll(uid, summary.count());
            }
            return Disk.ok();
        });
    }

    private void restoreAll(int uid, int count) {
        int last = 0;
        while (count > 0) {
            var rows = db.query("""
                    SELECT id,name,string_of_path,trash_path FROM `file`
                    WHERE user_id=? AND parent_id IS NULL AND id>? ORDER BY id LIMIT ?
                    """, (r, i) -> new SavedFile(r.getInt(1), r.getString(2), r.getString(3), r.getString(4)),
                    uid, last, BATCH);
            if (rows.isEmpty() || rows.size() > count) throw Disk.changedFile();
            var destinations = new HashMap<String, Destination>();
            for (var row : rows) restore(uid, row, destinations);
            last = rows.getLast().id();
            count -= rows.size();
        }
    }

    public JSONObject restore(String id, String revision) {
        return guard.write(s -> {
            int uid = s.uid();
            var file = disk.versioned(uid, Disk.id(id), revision, true);
            var saved = db.queryForObject("""
                    SELECT string_of_path,trash_path FROM `file` WHERE user_id=? AND id=? AND parent_id IS NULL
                    """, (r, i) -> new SavedFile(file.id(), file.name(), r.getString(1), r.getString(2)), uid, file.id());
            return restore(uid, saved, new HashMap<>());
        });
    }

    private record SavedFile(int id, String name, String ids, String path) {}
    private record Destination(int parent, String ids) {}

    private JSONObject restore(int uid, SavedFile file, Map<String, Destination> destinations) {
        if (file == null || file.path() == null || file.ids() == null) throw Disk.missing();
        var dest = destinations.computeIfAbsent(file.ids(), ids -> {
            int parent = paths.rebuild(uid, ids, JSON.parseObject(file.path()).getList("names", String.class));
            return new Destination(parent, paths.route(uid, parent).ids());
        });
        String name = availableName(uid, dest.parent(), file.name());
        Disk.changed(db.update("""
                UPDATE `file` SET parent_id=?,string_of_path=?,name=?,trash_path=NULL,
                    trashed_at=NULL,revision=revision+1
                WHERE user_id=? AND id=? AND parent_id IS NULL
                """, dest.parent(), dest.ids(), name, uid, file.id()));
        disk.invalidate(uid, dest.parent(), name);
        var result = Disk.ok();
        result.put("id", file.id());
        result.put("parentId", dest.parent());
        result.put("name", name);
        return result;
    }

    private String availableName(int uid, int parent, String name) {
        if (disk.named(uid, parent, name) == null) return name;
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 && name.length() - dot <= 21 ? name.substring(dot) : "";
        String stem = name.substring(0, name.length() - ext.length());
        for (int n = 1; n <= 12; n++) {
            String suffix = " (" + (n <= 10 ? Integer.toString(n) : UUID.randomUUID().toString().substring(0, 8)) + ")";
            int end = Math.min(stem.length(), 100 - suffix.length() - ext.length());
            if (end > 0 && Character.isHighSurrogate(stem.charAt(end - 1))) end--;
            String candidate = stem.substring(0, end) + suffix + ext;
            if (disk.named(uid, parent, candidate) == null) return candidate;
        }
        throw new Disk.Rejected("同名文件过多，请重试。", "Too many name conflicts. Retry.");
    }
}
