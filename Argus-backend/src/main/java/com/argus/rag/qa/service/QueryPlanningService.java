package com.argus.rag.qa.service;

import com.argus.rag.common.exception.BusinessException;
import com.argus.rag.metrics.MetricNames;
import com.argus.rag.qa.model.QueryPlanResult;
import com.argus.rag.qa.model.QueryPlanStrategy;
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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 查询规划服务。
 * 是 RAG（检索增强生成）系统中的 "查询规划器"——当用户提了一个问题后，
 * 它先调用大模型（LLM）来分析这个问题，然后决定应该用哪种检索策略去知识库中查找相关内容。
 * <p>
 * 调用大模型分析用户问题，决定采用哪种检索策略（直接、重写或分解），
 * 并生成对应的检索语句列表。规划失败时自动回退为 DIRECT 策略。
 * </p>
 */
@Service
public class QueryPlanningService {

    private static final Logger log = LoggerFactory.getLogger(QueryPlanningService.class);

    /** 检索语句最大数量限制 */
    private static final int MAX_QUERY_COUNT = 3;

    private final ChatClient queryPlanningChatClient;
    //提示词模板，内容就是那个 user.st 文件
    private final PromptTemplate queryPlanningUserPromptTemplate;
    private final MeterRegistry meterRegistry;

    /**
     * 构造函数。
     *
     * @param queryPlanningChatClient         查询规划专用的 ChatClient
     * @param queryPlanningUserPromptTemplate 查询规划用户提示词模板
     */
    public QueryPlanningService(
            @Qualifier("queryPlanningChatClient") ChatClient queryPlanningChatClient,
            @Qualifier("queryPlanningUserPromptTemplate") PromptTemplate queryPlanningUserPromptTemplate,
            MeterRegistry meterRegistry
    ) {
        this.queryPlanningChatClient = queryPlanningChatClient;
        this.queryPlanningUserPromptTemplate = queryPlanningUserPromptTemplate;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 对用户问题执行查询规划。
     * <p>
     * 调用大模型分析问题并返回检索策略和检索语句，结果缓存在 Redis（相同问题复用，跳过 LLM 调用），
     * 失败时回退为 DIRECT 策略。
     * </p>
     *
     * @param question 用户原始问题
     * @return 查询规划结果
     */
    @Cacheable(cacheNames = "queryPlan", key = "#question")
    public QueryPlanResult plan(String question) {
        String normalizedQuestion = requireQuestion(question);
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            Prompt planPrompt = queryPlanningUserPromptTemplate.create(Map.of("question", normalizedQuestion));
            QueryPlanResult rawResult = queryPlanningChatClient.prompt(planPrompt)
                    .call()
                    .entity(QueryPlanResult.class);
            sample.stop(Timer.builder(MetricNames.LLM_DURATION)
                    .tag("endpoint", "query_planning")
                    .register(meterRegistry));
            QueryPlanResult validatedPlan = validatePlan(rawResult, normalizedQuestion);
            meterRegistry.counter(MetricNames.QUERY_PLAN_STRATEGY,
                    "strategy", validatedPlan.strategy().name()).increment();
            log.info("查询规划完成: strategy={}, queries={}", validatedPlan.strategy(), validatedPlan.queries());
            return validatedPlan;
        } catch (RuntimeException exception) {
            sample.stop(Timer.builder(MetricNames.LLM_DURATION)
                    .tag("endpoint", "query_planning")
                    .register(meterRegistry));
            log.warn("查询规划失败，回退为直接检索: question={}", normalizedQuestion, exception);
            return QueryPlanResult.fallback(normalizedQuestion);
        }
    }

    /**
     * 校验规划结果，确保策略和检索语句有效。
     * 根据不同策略构建最终的检索语句列表。
     */
    private QueryPlanResult validatePlan(QueryPlanResult rawResult, String originalQuestion) {
        if (rawResult == null || rawResult.strategy() == null) {
            //空值防御：如果大模型返回了 null，或者返回的 JSON 里没有 strategy 字段，直接回退。
            return QueryPlanResult.fallback(originalQuestion);
        }

        /*
        GLOBAL 策略特殊处理：如果是全局查询，不需要大模型生成的 queries，直接用用户原始问题。
        为什么？因为 GLOBAL 场景（如"帮我总结所有文档"）用原问题检索效果最好，改写反而可能丢失语义。
         */
        if (rawResult.strategy() == QueryPlanStrategy.GLOBAL) {
            return new QueryPlanResult(QueryPlanStrategy.GLOBAL, List.of(originalQuestion));
        }
        Set<String> normalizedQueries = normalizeQueries(rawResult.queries());
        if (normalizedQueries.isEmpty()) {
            return QueryPlanResult.fallback(originalQuestion);
        }
        List<String> finalQueries = switch (rawResult.strategy()) {
            case DIRECT -> List.of(originalQuestion);//使用原始问题
            case REWRITE -> buildRewriteQueries(originalQuestion, normalizedQueries);
            case DECOMPOSE -> limitQueries(normalizedQueries);
            case GLOBAL -> List.of(originalQuestion);
        };
        if (finalQueries.isEmpty()) {
            return QueryPlanResult.fallback(originalQuestion);
        }
        return new QueryPlanResult(rawResult.strategy(), finalQueries);
    }

    /** 构建 REWRITE 策略的检索语句：原始问题 + 重写后的语句 */
    private List<String> buildRewriteQueries(String originalQuestion, Set<String> normalizedQueries) {
        LinkedHashSet<String> rewriteQueries = new LinkedHashSet<>();
        rewriteQueries.add(originalQuestion);
        rewriteQueries.addAll(normalizedQueries);
        return limitQueries(rewriteQueries);
    }

    /** 规范化检索语句：去除空白、去重 */
    private Set<String> normalizeQueries(List<String> queries) {
        LinkedHashSet<String> normalizedQueries = new LinkedHashSet<>();
        if (queries == null) {
            return normalizedQueries;
        }
        for (String query : queries) {
            if (!StringUtils.hasText(query)) {
                continue;
            }
            String normalized = query.replaceAll("\\s+", " ").trim();
            if (StringUtils.hasText(normalized)) {
                normalizedQueries.add(normalized);
            }
        }
        return normalizedQueries;
    }

    /** 限制检索语句数量不超过 {@link #MAX_QUERY_COUNT} */
    private List<String> limitQueries(Set<String> queries) {
        return queries.stream()
                .limit(MAX_QUERY_COUNT)
                .toList();
    }

    /** 渲染用户提示词模板（当前未使用，保留备用） */
    private String renderUserPrompt(String question) {
        return queryPlanningUserPromptTemplate.render(Map.of("question", question));
    }

    /** 校验问题非空并规范化空白字符 */
    private String requireQuestion(String question) {
        if (!StringUtils.hasText(question)) {
            throw new BusinessException("问题不能为空");
        }
        return question.replaceAll("\\s+", " ").trim();
    }
}
