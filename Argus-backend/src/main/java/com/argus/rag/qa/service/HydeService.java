package com.argus.rag.qa.service;

import com.argus.rag.metrics.MetricNames;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * HyDE（Hypothetical Document Embedding，假设文档嵌入）服务。
 * <p>
 * 核心思想：用户的问题是"疑问句"，知识库文档是"陈述句"，两者语义有 gap。
 * 先让 LLM 根据问题生成一段"假设的知识库文档片段"（陈述句），再用它去做向量检索，
 * 缩小疑问句与陈述句之间的语义距离，提升语义检索效果。
 * <p>
 * 生成失败时回退原问题，保证检索不中断。
 * </p>
 */
@Service
public class HydeService {

    private static final Logger log = LoggerFactory.getLogger(HydeService.class);

    private final ChatClient hydeChatClient;
    private final PromptTemplate hydePromptTemplate;
    private final MeterRegistry meterRegistry;

    public HydeService(
            @Qualifier("hydeChatClient") ChatClient hydeChatClient,
            @Qualifier("hydePromptTemplate") PromptTemplate hydePromptTemplate,
            MeterRegistry meterRegistry
    ) {
        this.hydeChatClient = hydeChatClient;
        this.hydePromptTemplate = hydePromptTemplate;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 根据用户问题生成假设的知识库文档片段。
     * <p>
     * 返回的假设文档是陈述句，语义上更接近知识库文档，用于向量检索。
     * 结果缓存在 Redis（相同问题复用，跳过 LLM 调用），生成失败时回退原问题。
     * </p>
     *
     * @param question 用户原始问题
     * @return 假设文档片段（或原问题，如果生成失败）
     */
    @Cacheable(cacheNames = "hyde", key = "#question")
    public String generateHypotheticalAnswer(String question) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            Prompt prompt = hydePromptTemplate.create(Map.of("question", question));
            String answer = hydeChatClient.prompt(prompt).call().content();
            sample.stop(Timer.builder(MetricNames.LLM_DURATION)
                    .tag("endpoint", "hyde")
                    .register(meterRegistry));
            return StringUtils.hasText(answer) ? answer.trim() : question;
        } catch (RuntimeException exception) {
            sample.stop(Timer.builder(MetricNames.LLM_DURATION)
                    .tag("endpoint", "hyde")
                    .register(meterRegistry));
            meterRegistry.counter(MetricNames.HYDE_FAILURES).increment();
            log.warn("HyDE 生成假设答案失败，回退原问题: question={}", question, exception);
            return question;
        }
    }
}
