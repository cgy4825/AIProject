package com.argus.rag.qa.model.dto;

import jakarta.validation.constraints.Size;

/** 更新 QA 会话请求 DTO（重命名 / 归档）。 */
public class UpdateQaSessionRequest {

    /** 会话标题，可选，最长 255 字符。 */
    @Size(max = 255, message = "标题长度不能超过 255")
    private String title;

    /** 会话状态，可选，ACTIVE / ARCHIVED。 */
    private String status;

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
