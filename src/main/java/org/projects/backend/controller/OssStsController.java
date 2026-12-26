package org.projects.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.projects.backend.service.STService;
import org.projects.backend.storage.Disk;
import org.projects.backend.storage.UploadTickets;
import org.projects.backend.utils.StsUsageSelector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class OssStsController {
    private final UploadTickets tickets;
    private final STService sts;
    private final ObjectMapper json;
    private final String bucket;
    private final String region;

    public OssStsController(UploadTickets tickets, STService sts, ObjectMapper json,
                            @Value("${aliyun.oss.bucket}") String bucket,
                            @Value("${aliyun.oss.region}") String region) {
        this.tickets = tickets;
        this.sts = sts;
        this.json = json;
        this.bucket = bucket;
        this.region = region;
    }

    @PostMapping("/api/oss/sts/")
    public Map<String,Object> getStsToken(@RequestParam Map<String,String> data) {
        if (!"2".equals(data.get("upload_protocol")))
            throw new Disk.Rejected("请更新客户端后重新上传。", "Update the client before uploading.");
        if (!StsUsageSelector.SINGLE_FILE_UPLOAD.equals(data.get("usage"))) throw Disk.stale();
        var target = UploadTickets.Target.of(data.get("parent_id"), data.get("string_of_path"), data.get("filename"));
        var ticket = tickets.issue(target, data.get("object_key"));
        var statement = Map.of("Effect", "Allow",
                "Action", List.of("oss:PutObject", "oss:AbortMultipartUpload", "oss:ListParts"),
                "Resource", List.of("acs:oss:*:*:" + bucket + "/" + ticket.stage()));
        try {
            var policy = json.writeValueAsString(Map.of("Version", "1", "Statement", List.of(statement)));
            var cred = sts.assumeRole(policy);
            return Map.of("error_message", ticket.overwrite() ? "same_file_name" : "success",
                    "accessKeyId", cred.getAccessKeyId(), "accessKeySecret", cred.getAccessKeySecret(),
                    "securityToken", cred.getSecurityToken(), "expiration", cred.getExpiration(),
                    "objectKey", ticket.stage(), "bucket", bucket, "region", region);
        } catch (Exception ex) {
            throw new IllegalStateException("STS unavailable", ex);
        }
    }
}
