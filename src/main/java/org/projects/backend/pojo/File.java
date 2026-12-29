package org.projects.backend.pojo;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class File {
    @TableId(type = IdType.AUTO)
    private Integer id;
    private String name;
    private LocalDateTime creationTime;
    private LocalDateTime lastModifiedTime;
    private Integer parentId;
    private Integer userId;
    private String type;
    private String stringOfPath;
    private Long revision;
}
