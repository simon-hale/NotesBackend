package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.file.GetFileInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.storage.ObjectsStore;
import org.projects.backend.utils.SessionGuard;
import org.projects.backend.utils.AccessTokenExtractor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class GetFileInfoServiceImpl implements GetFileInfoService {
    private final Disk disk;
    private final SessionGuard guard;
    private final ObjectsStore store;
    private final AccessTokenExtractor identity;

    @Override
    public JSONObject getFileURL(String id, String language) {
        int fileId = Disk.id(id);
        var snapshot = disk.file(identity.getCurrentUserId(), fileId);
        store.regular(snapshot.key());
        // HEAD is outside the transaction. Recheck the current key before signing locally.
        return guard.write(s -> {
            var entry = disk.file(s.uid(), fileId);
            if (!entry.key().equals(snapshot.key())) throw Disk.missing();
            var response = Disk.ok();
            response.put("url", store.download(entry));
            response.put("type", entry.type());
            return response;
        });
    }
}
