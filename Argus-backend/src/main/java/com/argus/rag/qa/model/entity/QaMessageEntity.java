package com.argus.rag.qa.model.entity;

import com.argus.rag.qa.model.enums.QaMessageRole;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** QA 消息实体，对应 qa_messages 表。 */
@Data
@TableName("qa_messages")
public class QaMessageEntity {

    /** 消息主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 所属会话 ID。 */
    private Long sessionId;
    /** 消息角色：USER / ASSISTANT。 */
    private QaMessageRole role;
    /** 消息内容。 */
    private String content;
    /** 关联 qa_records.id，回看历史时取完整引用/用量。 */
    private Long recordId;
    /** 创建时间。 */
    private LocalDateTime createdAt;
}
