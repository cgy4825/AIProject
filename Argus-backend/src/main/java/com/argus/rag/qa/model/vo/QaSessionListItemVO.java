package com.argus.rag.qa.model.vo;

import com.argus.rag.qa.model.enums.QaSessionStatus;

import java.time.LocalDateTime;

/** QA 会话列表项 VO。 */
public record QaSessionListItemVO(
        Long sessionId,
        String title,
        Long groupId,
        QaSessionStatus status,
        LocalDateTime lastMessageAt,
        Integer messageCount
) {
}
