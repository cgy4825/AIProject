package com.argus.rag.qa.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

/**
 * HyDE（假设文档嵌入）配置类。
 * <p>
 * 配置 HyDE 服务所需的大模型客户端和 Prompt 模板。
 * HyDE 服务负责根据用户问题生成假设的知识库文档片段，用于优化向量检索。
 * </p>
 */
@Configuration
public class HydeConfiguration {

    /**
     * 创建 HyDE 专用的 ChatClient。
     * <p>使用默认配置，无额外系统提示词和顾问。</p>
     *
     * @param chatClientBuilder Spring AI 提供的 ChatClient 构造器
     * @return HyDE 专用的 ChatClient 实例
     */
    @Bean("hydeChatClient")
    public ChatClient hydeChatClient(ChatClient.Builder chatClientBuilder) {
        return chatClientBuilder.build();
    }

    /**
     * 加载 HyDE 的用户提示词模板。
     * <p>模板文件路径：{@code prompts/hyde/user.st}，支持 {@code {question}} 变量插值。</p>
     *
     * @return HyDE 用户提示词模板
     */
    @Bean("hydePromptTemplate")
    public PromptTemplate hydePromptTemplate() {
        return PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/hyde/user.st"))
                .build();
    }
}
