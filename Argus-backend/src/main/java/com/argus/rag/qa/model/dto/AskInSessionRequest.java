package com.argus.rag.qa.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 在会话内提问的请求 DTO。 */
public class AskInSessionRequest {

    /** 用户问题文本，必填，最大长度 2000。 */
    @NotBlank(message = "问题不能为空")
    @Size(max = 2000, message = "问题长度不能超过 2000")
    private String question;

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }
}
