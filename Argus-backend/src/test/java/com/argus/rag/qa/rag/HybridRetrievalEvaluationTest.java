package com.argus.rag.qa.rag;

import com.argus.rag.document.mapper.DocumentMapper;
import com.argus.rag.document.model.entity.DocumentEntity;
import com.argus.rag.engine.elasticsearch.ElasticsearchChunkIndexService;
import com.argus.rag.engine.pgvector.PgVectorRetrievalAdapter;
import com.argus.rag.ingestion.mapper.DocumentChunkMapper;
import com.argus.rag.qa.model.QueryPlanResult;
import com.argus.rag.qa.model.QueryPlanStrategy;
import com.argus.rag.qa.service.QueryPlanningService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyString;

/**
 * 混合检索评测（集成测试）。
 * <p>
 * 用真实的知识库数据（西电研究生手册群组）评测三种检索策略的检索质量：
 * <ol>
 *   <li>纯向量检索（PGvector 语义匹配）</li>
 *   <li>纯关键词检索（ES + IK 分词精确匹配）</li>
 *   <li>混合检索（RRF 融合，对比 k=0/10/60）</li>
 * </ol>
 * 评测指标为 MRR（Mean Reciprocal Rank），衡量"正确文档排在第几位"。
 * <p>
 * 说明：本测试用 Mockito mock 查询规划服务（返回 DIRECT 策略），
 * 聚焦评测 RRF 融合本身的检索质量，不依赖 LLM 查询规划，避免消耗 token。
 * 运行前提：后端服务 + PostgreSQL + ES 可用，西电文档已完成向量化与索引。
 */
@SpringBootTest
@DisplayName("混合检索评测")
class HybridRetrievalEvaluationTest {

    private static final int TOP_K = 5;

    @Autowired
    private PgVectorRetrievalAdapter vectorRetrievalAdapter;

    @Autowired
    private ElasticsearchChunkIndexService elasticsearchChunkIndexService;

    @Autowired
    private DocumentChunkMapper documentChunkMapper;

    @Autowired
    private DocumentMapper documentMapper;

    /** 评测用例：问题 + 期望命中的文档文件名。 */
    private record EvalCase(String question, String expectedFile) {
    }

    private final List<EvalCase> cases = List.of(
            new EvalCase("硕士学制是几年？", "毕业管理规定.txt"),
            new EvalCase("最长学习年限是多少？", "毕业管理规定.txt"),
            new EvalCase("申请硕士学位的条件？", "硕士学位授予实施细则.txt"),
            new EvalCase("学术成果要求有哪些？", "硕士学位授予实施细则.txt"),
            new EvalCase("研究生违纪有哪些处分？", "研究生违纪处分办法.txt"),
            new EvalCase("学术不端怎么处理？", "研究生违纪处分办法.txt"),
            new EvalCase("研究生奖学金怎么评选？", "研究生奖学金制度.txt"),
            new EvalCase("学业奖学金覆盖哪些学生？", "研究生奖学金制度.txt"),
            new EvalCase("研究生学籍怎么管理？", "研究生管理规定.txt"),
            new EvalCase("研究生有哪些权利义务？", "研究生管理规定.txt"),
            new EvalCase("学术道德要求是什么？", "研究生学风道德建设.txt"),
            new EvalCase("诚信教育的内容？", "研究生学风道德建设.txt"),
            new EvalCase("2026年学位申请时间安排？", "2026年学位申请安排.txt"),
            new EvalCase("学位授予有哪几个批次？", "2026年学位申请安排.txt"),
            new EvalCase("计算机学院培养方案是什么？", "计算机学院2025级培养方案.txt"),
            new EvalCase("计算机学院的核心课程有哪些？", "计算机学院2025级培养方案.txt")
    );

    @Test
    @DisplayName("对比纯向量 / 纯关键词 / 混合检索（k=0/10/60）的 MRR")
    void evaluateHybridRetrieval() {
        Long groupId = resolveGroupId();
        Map<String, Long> docIdByFile = resolveDocuments(groupId);

        QueryPlanningService mockPlanning = Mockito.mock(QueryPlanningService.class);
        Mockito.when(mockPlanning.plan(anyString())).thenAnswer(invocation -> {
            String question = invocation.getArgument(0);
            return new QueryPlanResult(QueryPlanStrategy.DIRECT, List.of(question));
        });

        double vectorMrr = evaluateVector(groupId, docIdByFile);
        double keywordMrr = evaluateKeyword(groupId, docIdByFile);
        double hybridK0Mrr = evaluateHybrid(groupId, docIdByFile, 0, mockPlanning);
        double hybridK10Mrr = evaluateHybrid(groupId, docIdByFile, 10, mockPlanning);
        double hybridK60Mrr = evaluateHybrid(groupId, docIdByFile, 60, mockPlanning);

        printReport(vectorMrr, keywordMrr, hybridK0Mrr, hybridK10Mrr, hybridK60Mrr);
    }

    /** 解析评测目标群组 ID（取"毕业管理规定.txt"所属群组）。 */
    private Long resolveGroupId() {
        DocumentEntity sample = documentMapper.selectOne(
                new LambdaQueryWrapper<DocumentEntity>()
                        .eq(DocumentEntity::getFileName, "毕业管理规定.txt")
                        .last("LIMIT 1")
        );
        if (sample == null) {
            throw new IllegalStateException("未找到评测文档，请确认西电文档已上传");
        }
        return sample.getGroupId();
    }

    /** 解析群组下所有文档的文件名 → documentId 映射。 */
    private Map<String, Long> resolveDocuments(Long groupId) {
        List<DocumentEntity> documents = documentMapper.selectList(
                new LambdaQueryWrapper<DocumentEntity>()
                        .eq(DocumentEntity::getGroupId, groupId)
                        .eq(DocumentEntity::getDeleted, false)
        );
        Map<String, Long> result = new LinkedHashMap<>();
        for (DocumentEntity document : documents) {
            result.put(document.getFileName(), document.getId());
        }
        return result;
    }

    private double evaluateVector(Long groupId, Map<String, Long> docIdByFile) {
        double sum = 0;
        int valid = 0;
        for (EvalCase evalCase : cases) {
            Long expectedDocId = docIdByFile.get(evalCase.expectedFile());
            if (expectedDocId == null) continue;
            List<Long> resultDocIds = vectorRetrievalAdapter.search(groupId, evalCase.question(), TOP_K).stream()
                    .map(PgVectorRetrievalAdapter.VectorHit::documentId)
                    .toList();
            int rank = findRank(resultDocIds, expectedDocId);
            if (rank > 0) sum += 1.0 / rank;
            valid++;
        }
        return valid == 0 ? 0 : sum / valid;
    }

    private double evaluateKeyword(Long groupId, Map<String, Long> docIdByFile) {
        double sum = 0;
        int valid = 0;
        for (EvalCase evalCase : cases) {
            Long expectedDocId = docIdByFile.get(evalCase.expectedFile());
            if (expectedDocId == null) continue;
            List<Long> resultDocIds = elasticsearchChunkIndexService.search(groupId, evalCase.question(), TOP_K).stream()
                    .map(ElasticsearchChunkIndexService.KeywordHit::documentId)
                    .toList();
            int rank = findRank(resultDocIds, expectedDocId);
            if (rank > 0) sum += 1.0 / rank;
            valid++;
        }
        return valid == 0 ? 0 : sum / valid;
    }

    private double evaluateHybrid(Long groupId, Map<String, Long> docIdByFile, int rrfK, QueryPlanningService mockPlanning) {
        HybridChunkRetrievalService service = new HybridChunkRetrievalService(
                vectorRetrievalAdapter,
                elasticsearchChunkIndexService,
                documentChunkMapper,
                mockPlanning,
                documentMapper,
                1,
                rrfK
        );
        double sum = 0;
        int valid = 0;
        for (EvalCase evalCase : cases) {
            Long expectedDocId = docIdByFile.get(evalCase.expectedFile());
            if (expectedDocId == null) continue;
            List<Document> documents = service.retrieve(groupId, evalCase.question(), TOP_K).documents();
            List<Long> resultDocIds = documents.stream()
                    .map(document -> readDocumentId(document))
                    .toList();
            int rank = findRank(resultDocIds, expectedDocId);
            if (rank > 0) sum += 1.0 / rank;
            valid++;
        }
        return valid == 0 ? 0 : sum / valid;
    }

    private Long readDocumentId(Document document) {
        Object value = document.getMetadata().get("documentId");
        return value instanceof Number number ? number.longValue() : null;
    }

    private int findRank(List<Long> docIds, Long expectedDocId) {
        for (int i = 0; i < docIds.size(); i++) {
            if (expectedDocId.equals(docIds.get(i))) {
                return i + 1;
            }
        }
        return 0;
    }

    private void printReport(double vectorMrr, double keywordMrr, double hybridK0, double hybridK10, double hybridK60) {
        String separator = "==================================================";
        System.out.println();
        System.out.println(separator);
        System.out.println("           混合检索评测报告（MRR）");
        System.out.println(separator);
        System.out.printf("评测问题数: %d%n", cases.size());
        System.out.printf("返回 topK: %d%n", TOP_K);
        System.out.println(separator);
        System.out.printf("%-24s %s%n", "检索模式", "MRR");
        System.out.println(separator);
        System.out.printf("%-24s %.4f%n", "纯向量检索", vectorMrr);
        System.out.printf("%-24s %.4f%n", "纯关键词检索", keywordMrr);
        System.out.printf("%-24s %.4f%n", "混合检索 (k=0)", hybridK0);
        System.out.printf("%-24s %.4f%n", "混合检索 (k=10)", hybridK10);
        System.out.printf("%-24s %.4f%n", "混合检索 (k=60)", hybridK60);
        System.out.println(separator);
        double bestHybrid = Math.max(hybridK0, Math.max(hybridK10, hybridK60));
        String bestK = hybridK0 >= hybridK10 && hybridK0 >= hybridK60 ? "0"
                : hybridK10 >= hybridK60 ? "10" : "60";
        System.out.printf("最优混合检索: k=%s (MRR=%.4f)%n", bestK, bestHybrid);
        System.out.println(separator);
    }
}
