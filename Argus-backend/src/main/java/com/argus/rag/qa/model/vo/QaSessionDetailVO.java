package com.argus.rag.qa.model.vo;

import com.argus.rag.qa.model.enums.QaSessionStatus;

import java.time.LocalDateTime;
import java.util.List;

/** QA 会话详情 VO，含消息列表。 */
public record QaSessionDetailVO(
        Long sessionId,
        String title,
        Long groupId,
        QaSessionStatus status,
        LocalDateTime lastMessageAt,
        Integer messageCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<QaMessageVO> messages
) {
}
