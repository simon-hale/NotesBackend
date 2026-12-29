package org.projects.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.projects.backend.pojo.User;

@Mapper
public interface UserMapper extends BaseMapper<User> {
}
