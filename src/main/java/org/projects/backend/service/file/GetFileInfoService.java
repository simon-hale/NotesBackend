package org.projects.backend.service.file;

import com.alibaba.fastjson2.JSONObject;

public interface GetFileInfoService {
    JSONObject getFileURL(String idString, String language);
}
