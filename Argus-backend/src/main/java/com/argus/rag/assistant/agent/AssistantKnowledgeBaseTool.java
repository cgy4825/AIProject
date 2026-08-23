package com.argus.rag.assistant.agent;

import com.argus.rag.assistant.model.vo.tool.KnowledgeBaseSearchToolResponse;
import com.argus.rag.common.exception.BusinessException;
import com.argus.rag.qa.service.QaRetrievalService;
import com.argus.rag.qa.service.QaRetrievalService.QaRetrievalResult;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 知识库检索工具。
 * 是 ReactAgent 的 "知识库检索工具"——当 Agent 在推理过程中判断需要查知识库时，
 * 就会调用这个工具的 search() 方法，去知识库中检索相关文档片段，
 * 然后把证据返回给 Agent 用于生成回答
 * <p>作为 Spring AI Tool 暴露给 Agent，用于在 KB_SEARCH 模式下执行知识库检索。</p>
 * <p>工具名称：{@value #TOOL_NAME}，功能：根据用户查询检索知识库组中的相关文档片段。</p>
 */
@Component
public class AssistantKnowledgeBaseTool {

    public static final String TOOL_NAME = "knowledgeBaseSearch";
    public static final String GROUP_ID_CONTEXT_KEY = "groupId";
    public static final String RESULT_HOLDER_CONTEXT_KEY = "knowledgeBaseToolResultHolder";

    private static final String INSUFFICIENT_CODE = "INSUFFICIENT_EVIDENCE";
    private static final String INSUFFICIENT_MESSAGE = "检索到的有效证据不足，暂不回答。";

    private final QaRetrievalService qaRetrievalService;

    public AssistantKnowledgeBaseTool(QaRetrievalService qaRetrievalService) {
        this.qaRetrievalService = qaRetrievalService;
    }

    /**
     * 执行知识库检索。
     * <p>作为 Spring AI Tool 暴露给 ReactAgent，Agent 会在需要检索外部知识时自动调用。
     * 每次会话仅允许一次有效检索，重复调用会返回提示信息要求 Agent 基于已有证据作答。</p>
     * <p>检索结果通过 {@link AssistantKnowledgeBaseToolResultHolder} 记录引用列表，
     * 供 {@link AssistantAgentFacade} 在构建最终响应时使用。</p>
     *
     * @param query       用于检索知识库的查询文本，通常为用户的当前问题
     * @param toolContext Spring AI 工具上下文，包含 groupId 和结果持有器
     * @return 知识库检索结果，包含成功标识、证据列表和引用列表
     */
    @Tool(
            name = TOOL_NAME,
            description = "在当前已选择的知识库组内检索相关证据片段。只返回证据，不生成最终答案。"
    )
    public KnowledgeBaseSearchToolResponse search(
            @ToolParam(description = "用于检索知识库的查询文本，通常使用用户当前问题。") String query,
            ToolContext toolContext
    ) {
        Long groupId = readGroupId(toolContext);
        AssistantKnowledgeBaseToolResultHolder resultHolder = readResultHolder(toolContext);
        /*
        防重复调用：如果 Agent 已经调用过一次知识库检索，第二次调用时直接返回"你已经查过了，基于已有证据回答吧"。
        为什么要这样做？因为大模型有时会"犹豫"，反复调用工具想再查一次。限制只允许一次检索：
        节省成本：避免重复检索浪费资源
        防止循环：避免 Agent 陷入"查→不满意→再查→..."的死循环
        强制决策：让大模型基于已有证据做出回答
        注意 evidenceGuidance 字段明确告诉大模型："必须停止继续调用工具并生成最终回答"。
         */
        if (resultHolder.hasCompletedSearch()) {
            return new KnowledgeBaseSearchToolResponse(
                    false,
                    "DUPLICATE_TOOL_CALL",
                    "本轮已经完成过一次知识库检索，请基于上一条工具返回的 evidences 直接给出最终回答，不要再次调用工具。",
                    null,
                    "本轮知识库检索结果已经返回，必须停止继续调用工具并生成最终回答。",
                    List.of(),
                    resultHolder.currentCitations()
            );
        }
        String safeQuery = requireQuery(query);//校验 query 非空
        //调用 QaRetrievalService 执行混合检索
        // （内部走 QueryPlanningService → 双通道检索 → RRF 融合 → 聚类 → 证据评估 的完整流程）
        QaRetrievalResult result = qaRetrievalService.retrieveEvidence(groupId, safeQuery);
        //从结果中取出证据文档列表
        List<Document> documents = result.bundle().documents();
        /*
        检索无结果时：
        resultHolder.recordCitations(List.of())：记录空引用（标记检索已完成，虽然没找到）
        返回 found=false 的响应
        附上 evidenceLevel 和 evidenceGuidance（告诉大模型为什么没找到、应该怎么办）
        大模型看到这个响应后，会根据 evidenceGuidance（如"当前没有可用证据，必须直接拒答"）来生成拒答回复。
         */
        if (documents == null || documents.isEmpty()) {
            resultHolder.recordCitations(List.of());
            return new KnowledgeBaseSearchToolResponse(
                    false,
                    INSUFFICIENT_CODE,
                    INSUFFICIENT_MESSAGE,
                    result.bundle().evidenceLevel() == null ? null : result.bundle().evidenceLevel().name(),
                    result.bundle().evidenceGuidance(),
                    List.of(),
                    List.of()
            );
        }
        //有证据时：
        //把引用列表存入 resultHolder。这样 AssistantAgentFacade 在 Agent 执行完毕后可以从 holder 中取出引用，组装最终响应。
        resultHolder.recordCitations(result.citations());
        /*
        返回成功的响应：
            found=true
            附上证据等级和指导语
            把 Document 列表转换为 Evidence 列表（更简洁的结构，适合传给大模型）
            附上引用列表
         */
        return new KnowledgeBaseSearchToolResponse(
                true,
                null,
                null,
                result.bundle().evidenceLevel() == null ? null : result.bundle().evidenceLevel().name(),
                result.bundle().evidenceGuidance(),
                documents.stream().map(this::toEvidence).toList(),
                result.citations()
        );
    }

    private String requireQuery(String query) {
        if (!StringUtils.hasText(query)) {
            throw new BusinessException("知识库检索 query 不能为空");
        }
        return query.trim();
    }

    private Long readGroupId(ToolContext toolContext) {
        if (toolContext == null || toolContext.getContext() == null) {
            throw new BusinessException("知识库检索缺少工具上下文");
        }
        Object value = toolContext.getContext().get(GROUP_ID_CONTEXT_KEY);
        if (value instanceof Number number && number.longValue() > 0) {
            return number.longValue();
        }
        if (value instanceof String stringValue && StringUtils.hasText(stringValue)) {
            try {
                long parsed = Long.parseLong(stringValue);
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        throw new BusinessException("知识库检索缺少 groupId");
    }

    private AssistantKnowledgeBaseToolResultHolder readResultHolder(ToolContext toolContext) {
        Object value = toolContext.getContext().get(RESULT_HOLDER_CONTEXT_KEY);
        if (value instanceof AssistantKnowledgeBaseToolResultHolder holder) {
            return holder;
        }
        throw new BusinessException("知识库检索缺少结果上下文");
    }

    private KnowledgeBaseSearchToolResponse.Evidence toEvidence(Document document) {
        Map<String, Object> metadata = document.getMetadata();
        return new KnowledgeBaseSearchToolResponse.Evidence(
                readLong(metadata, "documentId"),
                readLong(metadata, "chunkId"),
                readInteger(metadata, "chunkIndex"),
                readText(metadata, "fileName"),
                readScore(metadata),
                document.getText()
        );
    }

    private Long readLong(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        return value instanceof Number number ? number.longValue() : null;
    }

    private Integer readInteger(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        return value instanceof Number number ? number.intValue() : null;
    }

    private double readScore(Map<String, Object> metadata) {
        Object value = metadata.get("score");
        return value instanceof Number number ? number.doubleValue() : 0D;
    }

    private String readText(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        return value instanceof String text ? text : null;
    }
}
