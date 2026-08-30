package com.argus.rag.qa.model.entity;

import com.argus.rag.qa.model.enums.QaSessionStatus;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** QA 会话实体，对应 qa_sessions 表。 */
@Data
@TableName("qa_sessions")
public class QaSessionEntity {

    /** 会话主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 会话所属用户 ID。 */
    private Long userId;
    /** 会话所属群组 ID。 */
    private Long groupId;
    /** 会话标题，首条消息自动命名。 */
    private String title;
    /** 会话状态：ACTIVE / ARCHIVED / DELETED。 */
    private QaSessionStatus status;
    /** 最后一条消息时间。 */
    private LocalDateTime lastMessageAt;
    /** 消息数冗余列，避免列表页 N+1 count。 */
    private Integer messageCount;
    /** 创建时间。 */
    private LocalDateTime createdAt;
    /** 更新时间。 */
    private LocalDateTime updatedAt;
}
