package org.projects.backend.storage;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class Disk {
    private final JdbcTemplate db;

    public static class Rejected extends RuntimeException {
        public final String chinese;
        public Rejected(String zh, String en) { super(en); chinese = zh; }
    }

    public static Rejected missing() {
        return new Rejected("目标不存在或不可访问。", "Item unavailable.");
    }

    public static Rejected stale() {
        return new Rejected("上传已失效或文件已变更，请刷新后重新选择文件。", "Upload expired or target changed. Refresh and select the file again.");
    }

    public static int id(String raw) {
        try {
            int n = Integer.parseInt(raw == null ? "" : raw.trim());
            if (n > 0) return n;
        } catch (NumberFormatException ignored) { }
        throw missing();
    }

    public static String name(String raw, boolean directory) {
        String value = raw == null ? "" : raw.strip();
        if (value.isBlank() || value.length() > 100 || value.equals(".") || value.equals("..")
                || value.chars().anyMatch(c -> Character.isISOControl(c) || "/\\*?".indexOf(c) >= 0)
                || directory && "root".equalsIgnoreCase(value))
            throw new Rejected("名称无效或超过 100 个字符。", "Invalid name or name longer than 100 characters.");
        return value;
    }

    // Only new user input is subject to this reservation. Existing trash paths must still rebuild.
    public static String newDirectoryName(String raw) {
        String value = name(raw, true);
        if ("root_parent".equals(value))
            throw new Rejected("该目录名已保留。", "This folder name is reserved.");
        return value;
    }

    public static String type(String name) {
        int dot = name.lastIndexOf('.');
        String suffix = dot < 0 ? "null" : name.substring(dot + 1);
        return suffix.length() <= 20 ? suffix : "null";
    }

    public static String uniqueKey(int uid, boolean stage) {
        return (stage ? "stage/" : "objects/") + uid + "/" + UUID.randomUUID().toString().replace("-", "");
    }

    public static JSONObject ok() { return JSONObject.of("error_message", "success"); }

    public static void changed(int rows) {
        if (rows != 1) throw stale();
    }

    public String path(int uid, int parent) {
        var ids = new ArrayDeque<Integer>();
        var seen = new HashSet<Integer>();
        int length = 0;
        Integer current = parent;
        while (current != null) {
            length += current.toString().length() + 1;
            if (length > 1000 || !seen.add(current)) throw missing();
            ids.push(current);
            var rows = db.queryForList("SELECT parent_id FROM directory WHERE id=? AND user_id=?",
                    Integer.class, current, uid);
            if (rows.size() != 1) throw missing();
            current = rows.getFirst();
        }
        var path = new StringBuilder();
        for (int id : ids) path.append(id).append('/');
        return path.toString();
    }

    public record Entry(int id, int parent, String name, String key, String type) {}

    private List<Entry> files(String predicate, Object... args) {
        return db.query("SELECT id,parent_id,name,object_key,type FROM `file` WHERE user_id=? AND " + predicate,
                (r, i) -> new Entry(r.getInt(1), r.getInt(2), r.getString(3), r.getString(4), r.getString(5)), args);
    }

    public Entry file(int uid, int id) {
        return checked(files("id=? AND parent_id IS NOT NULL", uid, id), uid);
    }

    public Entry versioned(int uid, int id, String revision, boolean trashed) {
        long expected = revisionNumber(revision);
        String state = trashed ? "IS NULL" : "IS NOT NULL";
        return checked(files("id=? AND revision=? AND parent_id " + state,
                uid, id, expected), uid);
    }

    public static long revisionNumber(String revision) {
        long expected;
        try {
            expected = Long.parseLong(revision);
        } catch (NumberFormatException invalid) {
            throw changedFile();
        }
        if (expected < 0 || !Long.toString(expected).equals(revision)) throw changedFile();
        return expected;
    }

    public static Rejected changedFile() {
        return new Rejected("文件已变更或不可用，请刷新后重试。", "File changed or unavailable. Refresh and try again.");
    }

    private Entry checked(List<Entry> rows, int uid) {
        var entry = rows.stream().findFirst().orElseThrow(Disk::changedFile);
        checkKey(uid, entry.key());
        return entry;
    }

    public static void checkKey(int uid, String key) {
        if (key == null || (!key.startsWith("user/" + uid + "/") && !key.startsWith("objects/" + uid + "/")))
            throw missing();
    }

    public Entry named(int uid, int parent, String name) {
        return files("parent_id=? AND name=?", uid, parent, name).stream().findFirst().orElse(null);
    }

    // Match MySQL's file-name collation, including on create/delete cycles with no row left.
    public void invalidate(int uid, int parent, String name) {
        invalidate(uid, parent, List.of(name));
    }

    public void invalidate(int uid, int parent, List<String> names) {
        if (names.isEmpty()) return;
        String slots = String.join(",", Collections.nCopies(names.size(), "?"));
        var params = new ArrayList<Object>();
        params.add(uid);
        params.add(parent);
        params.addAll(names);
        db.update("DELETE FROM notes_upload WHERE user_id=? AND parent_id=? AND filename IN (" + slots + ") AND done=0",
                params.toArray());
    }

    public void retire(String key) {
        db.update("INSERT INTO notes_gc(object_key,due_at) VALUES (?,NOW(6))", key);
    }
}
