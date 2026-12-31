package org.projects.backend;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.aliyuncs.auth.sts.AssumeRoleResponse;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.projects.backend.storage.ObjectCleanup;
import org.projects.backend.storage.Disk;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.projects.backend.storage.ObjectsStore;
import org.projects.backend.service.STService;
import org.projects.backend.utils.JwtUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "NOTES_TEST_MYSQL", matches = "1")
@SpringBootTest(properties = {
        "spring.config.location=optional:classpath:/notes-test-only.properties",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:13376/notes_guard_test?sslMode=REQUIRED",
        "spring.datasource.username=notes_lab", "spring.datasource.password=local-only",
        "jwt.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "notes.registration.enabled=true", "app.cors.allowed-origins=https://example.invalid",
        "aliyun.oss.bucket=test-bucket", "aliyun.oss.region=oss-test", "notes.cleanup.delay-ms=3600000"
})
@AutoConfigureMockMvc
class DiskIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired JwtUtil jwt;
    @Autowired ObjectCleanup cleanup;
    @MockitoBean ObjectsStore store;
    @MockitoBean STService sts;
    @MockitoSpyBean Disk disk;

    String username, user, other, root;
    int uid;

    @BeforeEach void fixture() throws Exception {
        assertEquals("notes_guard_test", db.queryForObject("SELECT DATABASE()", String.class));
        username = UUID.randomUUID().toString();
        uid = create(username);
        user = jwt.issue(uid, 0, true);
        other = jwt.issue(create(UUID.randomUUID().toString()), 0, true);
        root = db.queryForObject("SELECT id FROM directory WHERE user_id=?", String.class, uid);
        var cred = new AssumeRoleResponse.Credentials();
        cred.setAccessKeyId("test");
        cred.setAccessKeySecret("test");
        cred.setSecurityToken("test");
        cred.setExpiration("2099-01-01T00:00:00Z");
        when(sts.assumeRole(anyString())).thenReturn(cred);
        when(store.publish(anyString(),anyString())).thenReturn(LocalDateTime.of(2026,6,1,1,2,3));
        when(store.download(any())).thenReturn("https://example.invalid/file");
    }

    int create(String name) throws Exception {
        ok(api(null, "user/register", "username", name, "password", "test-only", "confirmedPassword", "test-only"));
        return db.queryForObject("SELECT id FROM `user` WHERE username=?", Integer.class, name);
    }

    JSONObject api(String token, String op, String... kv) throws Exception {
        var req = post("/api/" + op + "/");
        if (token != null) req.header("Authorization", "Bearer " + token);
        for (int i=0; i<kv.length; i+=2) req.param(kv[i],kv[i+1]);
        var res = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse();
        return JSON.parseObject(res.getContentAsByteArray());
    }

    static void ok(JSONObject response) { assertEquals("success", response.getString("error_message")); }
    static void denied(JSONObject response) { assertEquals("rejected", response.getString("error_code")); }

    JSONObject ticket(String token, String name, String key) throws Exception {
        return api(token, "oss/sts", "usage","SINGLE_FILE_UPLOAD","upload_protocol","2",
                "filename",name,"parent_id",root,"string_of_path",root+"/","object_key",key);
    }

    String issue(String name) throws Exception {
        var reply = ticket(user,name,"");
        assertTrue(List.of("success","same_file_name").contains(reply.getString("error_message")));
        String stage = reply.getString("objectKey");
        assertTrue(stage.startsWith("stage/"+uid+"/"));
        return stage;
    }

    JSONObject commit(String name,String stage) throws Exception {
        return api(user,"file/insert","filename",name,"parent_id",root,"string_of_path",root+"/","object_key",stage);
    }

    String field(String field) {
        return db.queryForObject("SELECT "+field+" FROM `file` WHERE user_id=?",String.class,uid);
    }

    // Read the current revision after a rename or overwrite.
    private void trashAndPurge(String id) throws Exception {
        String active = field("revision");
        denied(api(user,"file/delete","id",id));
        denied(api(user,"file/delete","id",id,"revision",active));
        ok(api(user,"file/trash","id",id,"revision",active));
        String trashed = field("revision");
        assertEquals(Long.parseLong(active) + 1, Long.parseLong(trashed));
        denied(api(other,"file/delete","id",id,"revision",trashed));
        denied(api(user,"file/delete","id",id,"revision",active));
        ok(api(user,"file/delete","id",id,"revision",trashed));
    }

    @Test void cookieLoginCsrfAndLogout() throws Exception {
        var csrf = mvc.perform(get("/api/user/csrf/")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(csrf);
        mvc.perform(post("/api/user/login/").param("username",username).param("password","test-only"))
                .andExpect(status().isForbidden());
        var login = mvc.perform(post("/api/user/login/").param("username",username).param("password","test-only")
                .cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk())
                .andReturn().getResponse();
        var result = JSON.parseObject(login.getContentAsByteArray());
        assertFalse(result.containsKey("token"));
        String tab = result.getString("sessionId");
        assertTrue(tab.matches("[0-9a-f]{64}"));
        Cookie auth = login.getCookie("notes-auth");
        assertNotNull(auth);
        assertTrue(auth.isHttpOnly() && auth.getSecure());
        var restored = mvc.perform(post("/api/user/auto-login/").cookie(auth))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals(tab, JSON.parseObject(restored.getContentAsByteArray()).getString("sessionId"));
        mvc.perform(post("/api/directory/init/").cookie(auth,csrf).header("X-Notes-Session",tab))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/user/logout/").cookie(auth,csrf).header("X-Notes-Session",tab)
                .header("X-XSRF-TOKEN",csrf.getValue()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/user/info/").cookie(auth).header("X-Notes-Session",tab))
                .andExpect(status().isUnauthorized());
        ok(api(user,"user/auto-login"));
    }

    @Test void cookieChangeCannotContinueOldTab() throws Exception {
        var csrf = mvc.perform(get("/api/user/csrf/")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        var a = new Cookie("notes-auth", jwt.issue(uid, 0, false));
        var b = new Cookie("notes-auth", jwt.issue(jwt.verify(other, true).uid(), 0, false));
        String first = tabId(a), second = tabId(b);
        assertNotEquals(first, second);
        for (String route : List.of("file/search", "file/trash", "file/restore", "file/delete",
                "file/trash-batch", "file/trash-summary", "file/restore-all", "file/delete-all",
                "file/modify/name", "user/logout")) {
            mvc.perform(post("/api/"+route+"/").cookie(b,csrf).header("X-XSRF-TOKEN",csrf.getValue())
                    .header("X-Notes-Session", first).param("scope","trash"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/file/search/").cookie(b,csrf).param("scope","trash")
                .header("X-XSRF-TOKEN",csrf.getValue())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/file/search/").cookie(b,csrf).param("scope","trash")
                .header("X-XSRF-TOKEN",csrf.getValue()).header("X-Notes-Session",second))
                .andExpect(status().isOk());
        mvc.perform(post("/api/file/search/").cookie(b,csrf).param("scope","trash")
                .header("X-XSRF-TOKEN",csrf.getValue()).header("X-Notes-Session",second,first))
                .andExpect(status().isUnauthorized());
        assertNotEquals(first, tabId(new Cookie("notes-auth", jwt.issue(uid, 0, false))));
    }

    private String tabId(Cookie cookie) throws Exception {
        var result = mvc.perform(post("/api/user/auto-login/").cookie(cookie))
                .andExpect(status().isOk()).andReturn().getResponse();
        return JSON.parseObject(result.getContentAsByteArray()).getString("sessionId");
    }

    @Test void mixedSearchAndBatchActionsProtectOwnersAndRevisions() throws Exception {
        int id = db.queryForObject("""
                SELECT GREATEST((SELECT MAX(id) FROM directory), COALESCE((SELECT MAX(id) FROM `file`),0))+1
                """, Integer.class);
        db.update("INSERT INTO directory(id,user_id,parent_id,name) VALUES(?,?,?,'报告')", id, uid, root);
        db.update("""
                INSERT INTO `file`(id,user_id,parent_id,name,creation_time,last_modified_time,object_key)
                VALUES (?,?,?,'报告',NOW(),NOW(),?)
                """, id, uid, id, "objects/" + uid + "/test");
        var mixed = api(user,"file/search","scope","disk","q","报告");
        ok(mixed);
        var rows = mixed.getJSONArray("items");
        assertEquals(2, rows.size());
        assertTrue(rows.getJSONObject(0).getBooleanValue("directory"));
        assertEquals("/", rows.getJSONObject(0).getString("path"));
        assertFalse(rows.getJSONObject(1).getBooleanValue("directory"));
        assertEquals("/报告", rows.getJSONObject(1).getString("path"));
        var pinyin = api(user,"file/search","scope","disk","q","baogoa").getJSONArray("items");
        assertEquals(2, pinyin.size());
        assertTrue(pinyin.getJSONObject(0).getBooleanValue("fuzzy"));
        assertTrue(pinyin.getJSONObject(0).getBooleanValue("directory"));
        assertFalse(pinyin.getJSONObject(1).getBooleanValue("directory"));
        assertTrue(api(other,"file/search","scope","disk","q","baogao").getJSONArray("items").isEmpty());
        var listing = api(user, "directory/id", "parent_id", Integer.toString(id));
        ok(listing);
        var listedFile = listing.getJSONArray("files").getJSONObject(0);
        assertEquals("0", listedFile.getString("revision"));
        assertEquals("报告", listedFile.getString("name"));
        assertEquals(19, listedFile.getString("creation_time").length());
        assertFalse(listedFile.containsKey("object_key"));
        assertEquals(id, listing.getJSONArray("paths").getJSONObject(1).getIntValue("id"));
        assertEquals(1, api(user,"file/search","scope","active","q","报告").getJSONArray("items").size());
        assertTrue(api(other,"file/search","scope","disk","q","报告").getJSONArray("items").isEmpty());
        assertTrue(api(user,"file/search","scope","disk","q","root").getJSONArray("items").isEmpty());
        denied(api(user,"file/search","scope","disk","q","报告","cursor","invalid"));
        denied(api(user,"file/url","id",""+id,"revision","1"));
        verify(store, never()).regular(any());
        denied(api(other,"file/trash-batch","items",id+":0"));
        ok(api(user,"file/trash-batch","items",id+":0"));
        assertEquals(1,api(user,"file/search","scope","trash","q","报告").getJSONArray("items").size());
        assertEquals(1,api(user,"file/search","scope","trash","q","bg").getJSONArray("items").size());
        var snapshot = api(user, "file/trash-summary").getString("snapshot");
        denied(api(other,"file/delete-all","snapshot",snapshot));
        ok(api(user,"file/restore-all","snapshot",snapshot));
        denied(api(user,"file/delete-all","snapshot",snapshot));
        ok(api(user,"file/url","id",""+id,"revision","2"));
    }

    @Test void pinyinFollowsLiteralResultsAcrossPages() throws Exception {
        for (int i = 0; i < 25; i++) {
            db.update("INSERT INTO directory(user_id,parent_id,name) VALUES(?,?,?)", uid, root, "baogao" + i);
        }
        db.update("INSERT INTO directory(user_id,parent_id,name) VALUES(?,?,'报告')", uid, root);
        var first = api(user,"file/search","scope","disk","q","baogao");
        assertEquals(24, first.getJSONArray("items").size());
        var next = api(user,"file/search","scope","disk","q","baogao","cursor",first.getString("next"));
        assertEquals(2, next.getJSONArray("items").size());
        assertFalse(next.getJSONArray("items").getJSONObject(0).getBooleanValue("fuzzy"));
        assertEquals("报告", next.getJSONArray("items").getJSONObject(1).getString("name"));
        assertEquals("", next.getString("next"));
    }

    @Test void groupedTrashIsConditionalAndPermanentDeletionQueuesExactKeys() throws Exception {
        ok(commit("a.txt", issue("a.txt")));
        ok(commit("b.txt", issue("b.txt")));
        var ids = db.queryForList("SELECT id FROM `file` WHERE user_id=? ORDER BY id", Integer.class, uid);
        var keys = db.queryForList("SELECT object_key FROM `file` WHERE user_id=?", String.class, uid);
        String stage = issue("A.txt");
        denied(api(user,"file/trash-batch","items",ids.getFirst()+":0,"+ids.getLast()+":1"));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM `file` WHERE user_id=? AND parent_id=?",Integer.class,uid,root));
        ok(api(user,"file/trash-batch","items",ids.getFirst()+":0,"+ids.getLast()+":0"));
        denied(commit("A.txt",stage));
        var summary = api(user,"file/trash-summary");
        assertEquals(2,summary.getIntValue("count"));
        ok(api(user,"file/delete-all","snapshot",summary.getString("snapshot")));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM `file` WHERE user_id=?",Integer.class,uid));
        for (var key : keys) {
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,key));
            verify(store, never()).delete(key);
        }
    }

    @Test void bulkEndpointsRequireCsrfAndRejectRevokedSessions() throws Exception {
        ok(commit("locked.txt", issue("locked.txt")));
        String id = field("id");
        var auth = new Cookie("notes-auth", jwt.issue(uid, 0, false));
        String tab = tabId(auth);
        ok(api(user, "user/logout"));
        for (String route : List.of("trash-batch", "trash-summary", "restore-all", "delete-all", "url", "search")) {
            String endpoint = "/api/file/" + route + "/";
            mvc.perform(post(endpoint).cookie(auth).header("X-Notes-Session", tab))
                    .andExpect(status().isForbidden());
            mvc.perform(post(endpoint).header("Authorization", "Bearer " + user))
                    .andExpect(status().isUnauthorized());
        }
        assertEquals(root, field("parent_id"));
        denied(api(other, "file/url", "id", id, "revision", "0"));
        verify(store, never()).regular(any());
    }

    @Test void logoutDuringOssCheckCannotReceiveASignedUrl() throws Exception {
        ok(commit("private.txt", issue("private.txt")));
        String id = field("id");
        var session = jwt.verify(user, true);
        doAnswer(call -> {
            db.update("INSERT INTO notes_revoked(user_id,jti,expires_ms) VALUES(?,?,?)",
                    uid, session.jti(), session.expiresMs());
            return null;
        }).when(store).regular(anyString());
        mvc.perform(post("/api/file/url/").header("Authorization", "Bearer " + user)
                .param("id", id).param("revision", "0")).andExpect(status().isUnauthorized());
        verify(store, never()).download(any());
    }

    @Test void concurrentOverlappingBatchesCommitOnlyOneWholeSelection() throws Exception {
        for (String name : List.of("a.txt", "b.txt", "c.txt")) ok(commit(name, issue(name)));
        var ids = db.queryForList("SELECT id FROM `file` WHERE user_id=? ORDER BY id", Integer.class, uid);
        var pair = race(
                () -> api(user, "file/trash-batch", "items", ids.get(0) + ":0," + ids.get(1) + ":0"),
                () -> api(user, "file/trash-batch", "items", ids.get(1) + ":0," + ids.get(2) + ":0"));
        boolean leftWon = "success".equals(pair.getFirst().getString("error_message"));
        ok(leftWon ? pair.getFirst() : pair.getLast());
        denied(leftWon ? pair.getLast() : pair.getFirst());
        assertEquals(List.of(leftWon ? ids.getLast() : ids.getFirst()), db.queryForList(
                "SELECT id FROM `file` WHERE user_id=? AND parent_id=? AND revision=0", Integer.class, uid, root));
        assertEquals(2, api(user, "file/trash-summary").getIntValue("count"));
    }

    @Test void changedRevisionDuringOssCheckCannotReceiveASignedUrl() throws Exception {
        ok(commit("before.txt", issue("before.txt")));
        String id = field("id");
        doAnswer(call -> {
            db.update("UPDATE `file` SET revision=revision+1 WHERE user_id=? AND id=?",uid,id);
            return null;
        }).when(store).regular(anyString());
        denied(api(user,"file/url","id",id,"revision","0"));
        verify(store, never()).download(any());
    }

    @Test void pagesAndRestoresMoreThanOneBatchEvenWhenTrashTimestampsTie() throws Exception {
        for (int i = 0; i < 205; i++) {
            db.update("""
                    INSERT INTO `file`(user_id,name,creation_time,last_modified_time,object_key,trashed_at,string_of_path,trash_path)
                    VALUES (?,?,NOW(),NOW(),?,'2026-06-01 12:34:56.123456',?,JSON_OBJECT('original','/','names',JSON_ARRAY()))
                    """, uid,"notes"+i+".pdf","objects/"+uid+"/"+i,root+"/");
        }
        for (String query : List.of("", "notes")) {
            String cursor = "";
            var seen = new java.util.HashSet<Integer>();
            do {
                var page = api(user,"file/search","scope","trash","q",query,"cursor",cursor);
                ok(page);
                for (var row : page.getList("items", JSONObject.class)) {
                    assertTrue(seen.add(row.getIntValue("id")));
                    assertFalse(row.getBooleanValue("directory"));
                }
                cursor = page.getString("next");
            } while (!cursor.isEmpty());
            assertEquals(205, seen.size());
        }
        var summary = api(user,"file/trash-summary");
        assertEquals(205, summary.getIntValue("count"));
        ok(api(user,"file/restore-all","snapshot",summary.getString("snapshot")));
        assertEquals(205,db.queryForObject("SELECT COUNT(*) FROM `file` WHERE user_id=? AND parent_id=?",Integer.class,uid,root));
    }

    @Test void staleRenameAfterRestoreOrOverwriteIsRejected() throws Exception {
        ok(commit("doc.md", issue("doc.md")));
        String id = field("id");
        denied(api(user,"file/modify/name","fileId",id,"parentId",root,"filenameNew","old.md"));
        ok(api(user,"file/trash","id",id,"revision","0"));
        ok(api(user,"file/restore","id",id,"revision","1"));
        denied(rename(id,"old.md","0"));
        assertEquals("doc.md", field("name"));
        ok(commit("doc.md", issue("doc.md")));
        denied(rename(id,"old.md","2"));
        assertEquals("3",field("revision"));
        ok(rename(id,"new.md","3"));
        assertEquals("new.md",field("name"));
        assertEquals("4",field("revision"));
    }

    private JSONObject rename(String id, String name, String revision) throws Exception {
        return api(user,"file/modify/name","fileId",id,"parentId",root,
                "filenameNew",name,"revision",revision);
    }

    @Test void concurrentRenamesOnlyOneWins() throws Exception {
        ok(commit("doc.md",issue("doc.md")));
        String id = field("id");
        var pair = race(() -> rename(id,"first.md","0"), () -> rename(id,"second.md","0"));
        assertEquals(1,pair.stream().filter(r -> "success".equals(r.get("error_message"))).count());
        assertEquals(1,pair.stream().filter(r -> "rejected".equals(r.get("error_code"))).count());
        assertEquals("1",field("revision"));
    }

    @Test void nativeAndPasswordRotation() throws Exception {
        var fresh = api(null,"user/token","username",username,"password","test-only").getString("token");
        ok(api(fresh,"user/auto-login"));
        ok(api(fresh,"user/logout"));
        unauthorized(fresh);
        ok(api(user,"user/update/password","cur_password","test-only","password","changed-test","confirmedPassword","changed-test"));
        unauthorized(user);
        ok(api(other,"user/auto-login"));
    }

    void unauthorized(String token) throws Exception {
        mvc.perform(get("/api/user/info/").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
    }

    @Test void reservedFolderNamesMatchBothClientsWithoutBlockingLegacyRestore() throws Exception {
        ok(api(user, "directory/create", "parent_id", root, "name", "folder"));
        String folder = db.queryForObject("SELECT id FROM directory WHERE user_id=? AND parent_id=?", String.class, uid, root);
        for (var name : List.of(" ROOT ", " root_parent ")) {
            denied(api(user, "directory/create", "parent_id", root, "name", name));
            denied(api(user, "directory/modify/name", "id", folder, "name", name));
        }
        db.update("UPDATE directory SET name='root_parent' WHERE id=?", folder);
        db.update("""
                INSERT INTO `file`(user_id,parent_id,name,creation_time,last_modified_time,object_key)
                VALUES (?,?,'old.pdf',NOW(),NOW(),?)
                """, uid, folder, "objects/" + uid + "/old");
        ok(api(user, "file/trash", "id", field("id"), "revision", "0"));
        ok(api(user, "directory/delete", "id", folder));
        var snapshot = api(user, "file/trash-summary").getString("snapshot");
        denied(api(user, "file/delete-all", "snapshot", "invalid"));
        ok(api(user, "file/restore-all", "snapshot", snapshot));
        assertEquals("root_parent", db.queryForObject("SELECT name FROM directory WHERE id=? AND user_id=?",
                String.class, field("parent_id"), uid));
    }

    @Test void ownersPathsAndRoots() throws Exception {
        denied(api(other,"directory/create","parent_id",root,"name","sample"));
        denied(api(user,"directory/delete","id",root));
        denied(api(user,"directory/modify/name","id",root,"name","new"));
        denied(ticket(other,"note.md",""));
        denied(api(user,"oss/sts","usage","SINGLE_FILE_UPLOAD","upload_protocol","2",
                "filename","note.md","parent_id",root,"string_of_path",""));
        verifyNoInteractions(sts);
        String stage=issue("note.md");
        verify(sts).assumeRole(contains("/"+stage));
        assertEquals(stage,ticket(user,"note.md",stage).getString("objectKey"));
        denied(ticket(user,"different.md",stage));
        denied(commit("other.md",stage));
        ok(commit("note.md",stage));
        String id=field("id");
        denied(api(other,"file/url","id",id));
        denied(api(other,"file/trash","id",id,"revision",field("revision")));
        denied(api(other,"file/modify/name","parentId",root,"fileId",id,"filenameNew","X","revision",field("revision")));
        verify(store,never()).download(any());
        ok(api(user,"file/url","id",id));
    }

    @Test void registrationAndOverwriteUseUploadTime() throws Exception {
        var original=LocalDateTime.of(2026,6,1,1,2,3);
        var newer=original.plusDays(1);
        when(store.publish(anyString(), anyString())).thenReturn(original, newer, original);
        ok(commit("clock.txt",issue("clock.txt")));
        assertEquals(original, timestamp("creation_time"));
        assertEquals(original, timestamp("last_modified_time"));
        ok(commit("clock.txt",issue("clock.txt")));
        assertEquals(newer, timestamp("last_modified_time"));
        String key=field("object_key");
        ok(commit("clock.txt",issue("clock.txt")));
        assertNotEquals(key,field("object_key"));
        assertEquals(original, timestamp("creation_time"));
        assertEquals(newer, timestamp("last_modified_time"));
    }

    LocalDateTime timestamp(String column) {
        return db.queryForObject("SELECT "+column+" FROM `file` WHERE user_id=?", LocalDateTime.class,uid);
    }

    @Test void legacyRenameDownloadAndDeleteKeepTheOriginalKey() throws Exception {
        String path=root+"/", key="user/"+uid+"/"+path+"原名.md";
        db.update("""
            INSERT INTO `file`(user_id,parent_id,name,string_of_path,type,object_key,creation_time,last_modified_time)
            VALUES (?,?,?,?,?,?,NOW(),NOW())
            """,uid,root,"原名.md",path,"md",key);
        String id=field("id");
        ok(api(user,"file/modify/name","fileId",id,"parentId",root,"filenameNew","新名.txt","revision",field("revision")));
        assertEquals(key,field("object_key"));
        assertEquals("txt",api(user,"file/url","id",id).getString("type"));
        verify(store).regular(key);
        trashAndPurge(id);
        verify(store,never()).delete(key);
        cleanup.sweep();
        verify(store).delete(key);
    }

    @Test void competingUploadsAndRename() throws Exception {
        String a=issue("a.txt"), b=issue("A.txt");
        var pair = race(() -> commit("a.txt",a), () -> commit("A.txt",b));
        assertEquals(1,pair.stream().filter(r -> "success".equals(r.get("error_message"))).count());
        String name=field("name"), key=field("object_key"), id=field("id");
        assertTrue(key.startsWith("objects/"+uid+"/"));
        ok(commit(name, name.equals("a.txt")?a:b));
        assertEquals(key,field("object_key"));
        String late=issue(name);
        ok(api(user,"file/modify/name","fileId",id,"parentId",root,"filenameNew","renamed.txt","revision",field("revision")));
        denied(commit(name,late));
        assertEquals(key,field("object_key"));
        assertEquals("renamed.txt",field("name"));
    }

    @Test void deletionAndLateReceipt() throws Exception {
        String first=issue("x");
        ok(commit("x",first));
        String id=field("id"), old=field("object_key");
        String next=issue("x");
        ok(commit("x",next));
        assertEquals(id,field("id"));
        assertNotEquals(old,field("object_key"));
        String late=issue("x");
        trashAndPurge(id);
        denied(commit("x",late));
        ok(commit("x",next));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM `file` WHERE user_id=?",Integer.class,uid));
        cleanup.sweep();
        verify(store).delete(old);
    }

    @Test void directoryCreateAgainstDelete() throws Exception {
        for (int i=0;i<12;i++) {
            String name="d"+i;
            ok(api(user,"directory/create","parent_id",root,"name",name));
            String id=db.queryForObject("SELECT id FROM directory WHERE user_id=? AND name=?",String.class,uid,name);
            var pair=race(() -> api(user,"directory/create","parent_id",id,"name","child"),
                    () -> api(user,"directory/delete","id",id));
            boolean kept="success".equals(pair.getFirst().get("error_message"));
            assertNotEquals(kept, "success".equals(pair.getLast().get("error_message")));
            assertEquals(kept?2:0, db.queryForObject("SELECT COUNT(*) FROM directory WHERE id=? OR parent_id=?",
                    Integer.class,id,id));
        }
    }

    @Test void allLogoutDuringPublish() throws Exception {
        String key=issue("slow");
        var started=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        doAnswer(call -> { started.countDown(); assertTrue(resume.await(10, TimeUnit.SECONDS)); return null; })
                .when(store).publish(eq(key),anyString());
        try (var pool=Executors.newSingleThreadExecutor()) {
            var pending=pool.submit(() -> mvc.perform(post("/api/file/insert/").header("Authorization","Bearer "+user)
                    .param("parent_id",root).param("filename","slow").param("string_of_path",root+"/")
                    .param("object_key",key)).andReturn().getResponse().getStatus());
            assertTrue(started.await(8,TimeUnit.SECONDS));
            try { ok(api(user,"user/logout-all")); } finally { resume.countDown(); }
            assertEquals(401,pending.get(10,TimeUnit.SECONDS));
        }
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM `file` WHERE user_id=?",Integer.class,uid));
    }

    @Test void accountRemovalAndDurableCleanup() throws Exception {
        ok(commit("discarded",issue("discarded")));
        String trashed=field("object_key");
        ok(api(user,"file/trash","id",field("id"),"revision",field("revision")));
        ok(commit("sample",issue("sample")));
        String key=db.queryForObject("SELECT object_key FROM `file` WHERE user_id=? AND parent_id IS NOT NULL",
                String.class,uid);
        String parent=root;
        for (int i=0;i<18;i++) {
            ok(api(user,"directory/create","parent_id",parent,"name","nested"));
            parent=db.queryForObject("SELECT id FROM directory WHERE user_id=? AND parent_id=?",String.class,uid,parent);
        }
        String unfinished=issue("unfinished");
        String job="@account-uploads/"+uid;
        denied(api(user,"user/delete","cur_password","wrong"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,job));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM notes_upload WHERE stage_key=?",Integer.class,unfinished));
        ok(api(user,"user/delete","cur_password","test-only"));
        unauthorized(user);
        ok(api(other,"directory/init"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_upload WHERE user_id=?",Integer.class,uid));
        assertEquals(1800,db.queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND,MIN(due_at),MAX(due_at)) FROM notes_gc WHERE object_key=?
                """,Integer.class,job));
        verify(store,never()).abortDeletedUploads(uid);
        when(store.abortDeletedUploads(uid)).thenThrow(new IllegalStateException()).thenReturn(true);
        when(store.listStagePage(uid)).thenReturn(List.of(unfinished)).thenReturn(List.of());
        doThrow(new IllegalStateException()).doNothing().when(store).delete(key);
        cleanup.sweep();
        verify(store).delete(trashed);
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=1",key));
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=1",job));
        cleanup.sweep();
        verify(store,times(2)).delete(key);
        verify(store).delete(unfinished);
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=2",job));
        cleanup.sweep();
        verify(store,times(3)).abortDeletedUploads(uid);
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=0",job));
        cleanup.sweep();
        verify(store,times(4)).abortDeletedUploads(uid);
        verify(store,never()).delete(job);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,job));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,key));
    }

    @Test void rollbackRestoresTheTicketAndDiscardsBothScans(@Autowired TransactionTemplate transactions) throws Exception {
        String stage=issue("pending");
        String job="@account-uploads/"+uid;
        transactions.executeWithoutResult(status -> {
            ok(assertDoesNotThrow(() -> api(user,"user/delete","cur_password","test-only")));
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,job));
            status.setRollbackOnly();
        });
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,job));
        assertEquals(stage,ticket(user,"pending",stage).getString("objectKey"));
        verifyNoInteractions(store);
    }

    @Test void deletedAccountWithNoTicketsStillCatchesLateUploads() throws Exception {
        String stage=issue("late");
        db.update("DELETE FROM notes_upload WHERE stage_key=?",stage);
        ok(api(user,"user/delete","cur_password","test-only"));
        when(store.abortDeletedUploads(uid)).thenReturn(true,false,true);
        when(store.listStagePage(uid)).thenReturn(List.of()).thenReturn(List.of(stage)).thenReturn(List.of());
        cleanup.sweep();
        verify(store,never()).delete(stage);
        String job="@account-uploads/"+uid;
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=0",job));
        cleanup.sweep();
        verify(store).delete(stage);
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=1",job));
        cleanup.sweep();
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,job));
    }

    @Test void concurrentReceiptAndDbRollback() throws Exception {
        String ticket=issue("同名 +1.txt");
        var pair=race(() -> commit("同名 +1.txt",ticket), () -> commit("同名 +1.txt",ticket));
        pair.forEach(DiskIntegrationTest::ok);
        String original=field("object_key");
        String next=issue("同名 +1.txt");
        doThrow(new IllegalStateException("test rollback")).doCallRealMethod()
                .when(disk).retire(original);
        mvc.perform(post("/api/file/insert/").header("Authorization","Bearer "+user)
                .param("string_of_path",root+"/").param("parent_id",root)
                .param("filename","同名 +1.txt").param("object_key",next))
                .andExpect(status().isServiceUnavailable());
        assertEquals(original,field("object_key"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,original));
        ok(commit("同名 +1.txt",next));
        assertNotEquals(original,field("object_key"));
    }

    @Test void nestedFolderAndExpiredTicket() throws Exception {
        ok(api(user,"directory/create","parent_id",root,"name","目录"));
        var listing=api(user,"directory/init");
        ok(listing);
        String child=listing.getJSONArray("directories").getJSONObject(0).getString("id");
        String path=root+"/"+child+"/";
        var issued=api(user,"oss/sts","upload_protocol","2","usage","SINGLE_FILE_UPLOAD",
                "string_of_path",path,"parent_id",child,"filename","nested.md");
        ok(issued);
        String stage=issued.getString("objectKey");
        assertEquals(1,db.update("UPDATE notes_upload SET expires_at=NOW(6) WHERE stage_key=?",stage));
        denied(api(user,"file/insert","parent_id",child,"string_of_path",path,"filename","nested.md","object_key",stage));
        verifyNoInteractions(store);
        ok(api(user,"directory/delete","id",child));
    }

    @Test void uploadFailureLeavesTheOldObjectLive() throws Exception {
        ok(commit("old.md",issue("old.md")));
        String before=field("object_key");
        String key=issue("old.md");
        doThrow(new IllegalStateException("test service interruption"))
                .doReturn(LocalDateTime.of(2026,6,1,1,2,4)).when(store).publish(eq(key),anyString());
        mvc.perform(post("/api/file/insert/").header("Authorization","Bearer "+user)
                .param("string_of_path",root+"/").param("parent_id",root)
                .param("filename","old.md").param("object_key",key)).andExpect(status().isServiceUnavailable());
        assertEquals(before,field("object_key"));
        ok(commit("old.md",key));
        assertNotEquals(before,field("object_key"));
    }

    @Test void staleCreateCannotRestoreADeletedName() throws Exception {
        String early=issue("photo.jpg");
        String later=issue("photo.jpg");
        ok(commit("photo.jpg",later));
        trashAndPurge(field("id"));
        denied(commit("photo.jpg",early));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM `file` WHERE user_id=?",Integer.class,uid));
    }

    List<JSONObject> race(Callable<JSONObject> first, Callable<JSONObject> second) throws Exception {
        var barrier=new CyclicBarrier(2);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(() -> { barrier.await(5,TimeUnit.SECONDS); return first.call(); });
            var b=pool.submit(() -> { barrier.await(5,TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS));
        }
    }
}
