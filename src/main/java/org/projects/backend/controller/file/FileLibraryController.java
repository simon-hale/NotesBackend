package org.projects.backend.controller.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.impl.file.FileLibraryService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class FileLibraryController {
    private final FileLibraryService library;

    @PostMapping("/api/file/trash/")
    public JSONObject trash(@RequestParam String id, @RequestParam String revision) {
        return library.trash(id, revision);
    }

    @PostMapping("/api/file/restore/")
    public JSONObject restore(@RequestParam String id, @RequestParam String revision) {
        return library.restore(id, revision);
    }

    @PostMapping("/api/file/search/")
    public JSONObject search(@RequestParam String scope,
                             @RequestParam(defaultValue = "") String q,
                             @RequestParam(defaultValue = "") String cursor) {
        return library.search(scope, q, cursor);
    }
}
