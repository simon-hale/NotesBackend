package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.file.GetFileInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.storage.ObjectsStore;
import org.projects.backend.utils.SessionGuard;
import org.projects.backend.utils.AccessTokenExtractor;
import org.springframework.stereotype.Service;

import java.util.concurrent.Semaphore;

@Service
@RequiredArgsConstructor
public class GetFileInfoServiceImpl implements GetFileInfoService {
    private final Disk disk;
    private final SessionGuard guard;
    private final ObjectsStore store;
    private final AccessTokenExtractor identity;
    private final Semaphore metadataSlots = new Semaphore(8);

    @Override
    public JSONObject getFileURL(String id, String revision) {
        int fileId = Disk.id(id);
        var snapshot = active(identity.getCurrentUserId(), fileId, revision);
        if (!metadataSlots.tryAcquire())
            throw new Disk.Rejected("下载请求较多，请稍后重试。", "Too many download requests. Retry shortly.");
        try {
            store.regular(snapshot.key());
        } finally {
            metadataSlots.release();
        }
        // HEAD is outside the transaction. Recheck the current key before signing locally.
        return guard.write(s -> {
            var entry = active(s.uid(), fileId, revision);
            if (!entry.key().equals(snapshot.key())) throw Disk.missing();
            var response = Disk.ok();
            response.put("url", store.download(entry));
            response.put("type", entry.type());
            return response;
        });
    }

    private Disk.Entry active(int uid, int id, String revision) {
        return revision == null ? disk.file(uid, id) : disk.versioned(uid, id, revision, false);
    }
}
