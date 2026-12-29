package org.projects.backend.service.impl.directory;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.projects.backend.mapper.DirectoryMapper;
import org.projects.backend.storage.DirectoryPaths;
import org.projects.backend.mapper.FileMapper;
import org.projects.backend.pojo.Directory;
import org.projects.backend.pojo.File;
import org.projects.backend.service.directory.GetDirectoryInfoService;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.LanguagesSelector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;

@Service
@Transactional(readOnly = true)
public class GetDirectoryInfoServiceImpl implements GetDirectoryInfoService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private DirectoryMapper directoryMapper;

    @Autowired
    private FileMapper fileMapper;

    @Autowired
    private DirectoryPaths paths;

    @Autowired
    private AccessTokenExtractor accessTokenExtractor;

    @Override
    public JSONObject getAllDirectoryInfoByInit(String language) {
        JSONObject resp = new JSONObject();
        Integer userId = accessTokenExtractor.getCurrentUserId();
        QueryWrapper<Directory> queryWrapperRootDir = new QueryWrapper<>();
        Directory directoryRoot;
        try{
            queryWrapperRootDir.select("id").eq("user_id", userId);
            queryWrapperRootDir.isNull("parent_id");
            directoryRoot = directoryMapper.selectOne(queryWrapperRootDir);
            if (directoryRoot == null) {
                switch (language) {
                    case LanguagesSelector.zh_CN: resp.put("error_message", "根目录查询结果为空"); break;
                    case LanguagesSelector.en_US:
                    default: resp.put("error_message", "Root directory query is null.");
                }
                return resp;
            }
            listChildren(resp, userId, directoryRoot.getId());
            resp.put("root_id", directoryRoot.getId());
        } catch (Exception e) {
            switch (language) {
                case LanguagesSelector.zh_CN: resp.put("error_message", "数据库查询出错"); break;
                case LanguagesSelector.en_US:
                default: resp.put("error_message", "Database query error.");
            }
            return resp;
        }
        resp.put("error_message", "success");
        return resp;
    }

    @Override
    public JSONObject getAllDirectoryInfoByParentId(String idString, String language) {
        JSONObject resp = new JSONObject();
        Integer userId = accessTokenExtractor.getCurrentUserId();
        if (idString == null || idString.isBlank()) {
            switch (language) {
                case LanguagesSelector.zh_CN:
                    resp.put("error_message", "目录 ID 不能为空。");
                    break;
                case LanguagesSelector.en_US:
                default:
                    resp.put(
                            "error_message",
                            "The directory ID cannot be empty."
                    );
            }
            return resp;
        }
        Integer parentId;
        try {
            parentId = Integer.valueOf(idString.trim());
        } catch (NumberFormatException e) {
            switch (language) {
                case LanguagesSelector.zh_CN:
                    resp.put("error_message", "目录 ID 格式不正确。");
                    break;
                case LanguagesSelector.en_US:
                default:
                    resp.put(
                            "error_message",
                            "The directory ID is invalid."
                    );
            }
            return resp;
        }
        Directory directoryVerify;
        try {
            directoryVerify = directoryMapper.selectOne(new QueryWrapper<Directory>()
                    .select("id").eq("id", parentId).eq("user_id", userId));
            if (directoryVerify == null) {
                switch (language) {
                    case LanguagesSelector.zh_CN: resp.put("error_message", "目录不存在"); break;
                    case LanguagesSelector.en_US:
                    default: resp.put("error_message", "Directory does not exist.");
                }
                return resp;
            }
            resp.put("paths", paths.route(userId, parentId).segments());
            listChildren(resp, userId, parentId);
        } catch (Exception e) {
            switch (language) {
                case LanguagesSelector.zh_CN: resp.put("error_message", "数据库查询出错"); break;
                case LanguagesSelector.en_US:
                default: resp.put("error_message", "Database query error.");
            }
            return resp;
        }
        resp.put("error_message", "success");
        return resp;
    }

    private void listChildren(JSONObject resp, int userId, int parentId) {
        var folders = directoryMapper.selectList(new QueryWrapper<Directory>().select("id", "name")
                .eq("user_id", userId).eq("parent_id", parentId));
        var directories = new ArrayList<JSONObject>(folders.size());
        for (var folder : folders) {
            directories.add(JSONObject.of("id", folder.getId(), "name", folder.getName()));
        }
        resp.put("directories", directories);

        var entries = fileMapper.selectList(new QueryWrapper<File>()
                .select("id", "name", "revision", "creation_time", "last_modified_time", "type")
                .eq("user_id", userId).eq("parent_id", parentId));
        var files = new ArrayList<JSONObject>(entries.size());
        for (var file : entries) {
            files.add(JSONObject.of("id", file.getId(), "revision", file.getRevision().toString(),
                    "name", file.getName(), "type", file.getType(),
                    "creation_time", TIME.format(file.getCreationTime()),
                    "last_modified_time", TIME.format(file.getLastModifiedTime())));
        }
        resp.put("files", files);
    }
}
