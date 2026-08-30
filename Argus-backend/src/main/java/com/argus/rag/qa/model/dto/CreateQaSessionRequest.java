package com.argus.rag.qa.model.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** 创建 QA 会话请求 DTO。 */
public class CreateQaSessionRequest {

    /** 目标群组 ID，必填，必须为正整数。 */
    @NotNull(message = "groupId 不能为空")
    @Positive(message = "groupId 非法")
    private Long groupId;

    public Long getGroupId() {
        return groupId;
    }

    public void setGroupId(Long groupId) {
        this.groupId = groupId;
    }
}
