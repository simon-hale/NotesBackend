package org.projects.backend.service.file;

import com.alibaba.fastjson2.JSONObject;


public interface InsertFileInfoService {
    JSONObject insertFileInfo(String stringOfPath, String fileName, String parentDirectoryId, String language, String stageKey);
}
