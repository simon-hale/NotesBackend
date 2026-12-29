package org.projects.backend.controller.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.impl.file.FileLibraryService;
import org.projects.backend.service.impl.file.FileSearch;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class FileLibraryController {
    private final FileLibraryService library;
    private final FileSearch search;

    @PostMapping("/api/file/trash/")
    public JSONObject trash(@RequestParam String id, @RequestParam String revision) {
        return library.trash(id, revision);
    }

    @PostMapping("/api/file/trash-batch/")
    public JSONObject trashBatch(@RequestParam String items) {
        return library.trashBatch(items);
    }

    @PostMapping("/api/file/trash-summary/")
    public JSONObject trashSummary() {
        return library.trashSummary();
    }

    @PostMapping("/api/file/restore-all/")
    public JSONObject restoreAll(@RequestParam String snapshot) {
        return library.applyToTrash(snapshot, false);
    }

    @PostMapping("/api/file/delete-all/")
    public JSONObject deleteAll(@RequestParam String snapshot) {
        return library.applyToTrash(snapshot, true);
    }

    @PostMapping("/api/file/restore/")
    public JSONObject restore(@RequestParam String id, @RequestParam String revision) {
        return library.restore(id, revision);
    }

    @PostMapping("/api/file/search/")
    public JSONObject search(@RequestParam String scope,
                             @RequestParam(defaultValue = "") String q,
                             @RequestParam(defaultValue = "") String cursor) {
        return search.page(scope, q, cursor);
    }
}
