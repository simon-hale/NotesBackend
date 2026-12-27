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

    // Each caller owns exactly one file. Read its current revision after rename or overwrite.
    private void trashAndPurge(String id) throws Exception {
        String active = field("revision");
        denied(api(user,"file/delete","id",id));  // Legacy clients cannot bypass Trash.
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
        assertFalse(JSON.parseObject(login.getContentAsByteArray()).containsKey("token"));
        Cookie auth = login.getCookie("notes-auth");
        assertNotNull(auth);
        assertTrue(auth.isHttpOnly() && auth.getSecure());
        mvc.perform(post("/api/directory/init/").cookie(auth,csrf)).andExpect(status().isForbidden());
        mvc.perform(post("/api/user/logout/").cookie(auth,csrf).header("X-XSRF-TOKEN",csrf.getValue()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/user/info/").cookie(auth)).andExpect(status().isUnauthorized());
        ok(api(user,"user/auto-login"));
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
        denied(api(other,"file/modify/name","parentId",root,"fileId",id,"filenameNew","X"));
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
        ok(api(user,"file/modify/name","fileId",id,"parentId",root,"filenameNew","新名.txt"));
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
        ok(api(user,"file/modify/name","fileId",id,"parentId",root,"filenameNew","renamed.txt"));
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
        ok(commit("sample",issue("sample")));
        String key=field("object_key");
        String parent=root;
        for (int i=0;i<18;i++) {
            ok(api(user,"directory/create","parent_id",parent,"name","nested"));
            parent=db.queryForObject("SELECT id FROM directory WHERE user_id=? AND parent_id=?",String.class,uid,parent);
        }
        denied(api(user,"user/delete","cur_password","wrong"));
        ok(api(user,"user/delete","cur_password","test-only"));
        unauthorized(user);
        ok(api(other,"directory/init"));
        doThrow(new IllegalStateException()).doNothing().when(store).delete(key);
        cleanup.sweep();
        assertEquals(1,db.update("UPDATE notes_gc SET due_at=NOW(6) WHERE object_key=? AND attempts=1",key));
        cleanup.sweep();
        verify(store,times(2)).delete(key);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM notes_gc WHERE object_key=?",Integer.class,key));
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
