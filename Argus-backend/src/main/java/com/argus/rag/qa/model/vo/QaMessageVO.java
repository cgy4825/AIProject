package com.argus.rag.qa.model.vo;

import com.argus.rag.qa.model.enums.QaMessageRole;

import java.time.LocalDateTime;

/** QA 消息 VO。 */
public record QaMessageVO(
        Long messageId,
        QaMessageRole role,
        String content,
        Long recordId,
        LocalDateTime createdAt
) {
}
