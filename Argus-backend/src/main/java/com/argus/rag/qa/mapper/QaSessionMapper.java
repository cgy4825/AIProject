package com.argus.rag.qa.mapper;

import com.argus.rag.qa.model.entity.QaSessionEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** QA 会话 Mapper，查询在 Service 层用 LambdaQueryWrapper 构造。 */
@Mapper
public interface QaSessionMapper extends BaseMapper<QaSessionEntity> {
}
