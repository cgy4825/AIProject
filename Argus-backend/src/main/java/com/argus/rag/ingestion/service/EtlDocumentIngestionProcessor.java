package com.argus.rag.ingestion.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.argus.rag.common.exception.BusinessException;
import com.argus.rag.document.mapper.DocumentMapper;
import com.argus.rag.document.model.entity.DocumentEntity;
import com.argus.rag.ingestion.service.pipeline.ChunkService;
import com.argus.rag.ingestion.model.entity.DocumentChunkEntity;
import com.argus.rag.ingestion.service.pipeline.parser.DocumentParserFactory;
import com.argus.rag.ingestion.service.pipeline.reader.StoredObjectDocumentReader;
import com.argus.rag.ingestion.service.pipeline.transformer.StructureAwareChunkTransformer;
import com.argus.rag.ingestion.service.pipeline.transformer.TextCleanupTransformer;
import com.argus.rag.ingestion.vector.VectorIngestionService;
import com.argus.rag.engine.storage.ObjectStorageService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;

import java.util.List;

/**
 * 文档 ETL 摄入处理器，实现完整的 Extract-Transform-Load 流程。
 *
 * <h3>ETL 流水线</h3>
 * <p>处理过程分为以下阶段，每步均有日志追踪：</p>
 * <ol>
 *     <li><b>查找文档</b> —— 根据 documentId 和 groupId 从数据库查询文档实体</li>
 *     <li><b>文档读取（Extract）</b> —— 通过 {@link StoredObjectDocumentReader}
 *         从 MinIO 下载文件并解析为 Spring AI Document</li>
 *     <li><b>文本清洗（Transform）</b> —— 通过 {@link TextCleanupTransformer}
 *         去除空行、特殊字符等噪音</li>
 *     <li><b>预览文本落库</b> —— 合并清洗后文本的前 {@value #PREVIEW_MAX_LENGTH} 个字符
 *         写入文档表作为预览内容</li>
 *     <li><b>文档切片（Transform）</b> —— 通过 {@link StructureAwareChunkTransformer}
 *         将长文本按结构边界分割为语义完整的切片</li>
 *     <li><b>切片落库（Load）</b> —— 通过 {@link ChunkService} 将切片持久化到数据库</li>
 *     <li><b>向量写入（Load）</b> —— 通过 {@link VectorIngestionService}
 *         将切片写入向量数据库</li>
 * </ol>
 *
 * <h3>异常处理</h3>
 * <p>任何阶段失败都会中断流水线并抛出相应的业务异常，
 * 不会静默吞掉错误，确保问题可追溯。</p>
 *
 * @author Argus-RAG Team
 * @since 1.0.0
 */
/*
---

## 📌 总结：关键设计思想

| 设计 | 目的 | 在代码中的体现 |
|------|------|---------------|
| **ETL 流水线** | 结构化处理流程 | Extract → Transform → Load 三阶段 |
| **管道模式** | 每步独立，可替换 | 每个 Transformer 独立实现 |
| **Spring AI Document** | 统一数据模型 | 贯穿整个流水线 |
| **结构感知切片** | 保持语义完整 | 按标题/段落/句子切分 |
| **预览文本** | 前端展示用 | 截取前 200 字符 |
| **分批插入** | 避免 SQL 超长 | 按 PostgreSQL 参数上限分批 |
| **向量批次写入** | 控制内存 | 每批 9 条（可配置） |
| **详细日志** | 便于排查 | 每步都有 INFO 日志 |

---
 */
@Slf4j
public class EtlDocumentIngestionProcessor implements DocumentIngestionProcessor {



    /** 文档不存在时的错误消息 */
    private static final String DOCUMENT_NOT_FOUND_MESSAGE = "待入库文档不存在";

    /** 预览文本的最大长度 */
    private static final int PREVIEW_MAX_LENGTH = 200;

    /** 文档数据访问层 */
    private final DocumentMapper documentMapper;

    /** 对象存储服务 */
    private final ObjectStorageService storageService;

    /** 文档解析器工厂 */
    private final DocumentParserFactory parserFactory;

    /** 文本清洗转换器 */
    private final TextCleanupTransformer textCleanupTransformer;

    /** 结构感知切片转换器 */
    private final StructureAwareChunkTransformer chunkTransformer;

    /** 切片存储服务 */
    private final ChunkService chunkService;

    /** 向量写入服务 */
    private final VectorIngestionService vectorService;

    /**
     * 构造 ETL 文档摄入处理器。
     *
     * @param documentMapper          文档数据访问层
     * @param storageService          对象存储服务
     * @param parserFactory           文档解析器工厂
     * @param textCleanupTransformer  文本清洗转换器
     * @param chunkTransformer        结构感知切片转换器
     * @param chunkService            切片存储服务
     * @param vectorService           向量写入服务
     */
    public EtlDocumentIngestionProcessor(
            DocumentMapper documentMapper,
            ObjectStorageService storageService,
            DocumentParserFactory parserFactory,
            TextCleanupTransformer textCleanupTransformer,
            StructureAwareChunkTransformer chunkTransformer,
            ChunkService chunkService,
            VectorIngestionService vectorService
    ) {
        this.documentMapper = documentMapper;
        this.storageService = storageService;
        this.parserFactory = parserFactory;
        this.textCleanupTransformer = textCleanupTransformer;
        this.chunkTransformer = chunkTransformer;
        this.chunkService = chunkService;
        this.vectorService = vectorService;
    }

    /**
     * 执行完整的文档 ETL 流水线。
     *
     * <p>按顺序执行：查找文档 → 读取解析 → 文本清洗 → 预览落库 →
     * 切片 → 切片落库 → 向量写入。每步完成后输出 INFO 级别日志。</p>
     *
     * @param documentId 待处理文档的 ID
     * @param groupId    文档所属群组的 ID
     * @throws BusinessException 当文档不存在、预览写入失败或任一步骤发生异常时抛出
     */
    @Override
    public void process(Long documentId, Long groupId) {
        log.info("开始执行文档ETL: documentId={}, groupId={}", documentId, groupId);
        DocumentEntity documentEntity = findDocument(documentId, groupId);
        StoredObjectDocumentReader reader =
                new StoredObjectDocumentReader(storageService, parserFactory, documentEntity);
        List<Document> rawDocuments = reader.get();
        /*
        ① 从 MinIO 下载文件（根据 storageBucket + storageObjectKey）
        │
        ▼
        ② 根据文件扩展名选择解析器
           · .pdf  → PdfParser
           · .docx → DocxParser
           · .txt  → TextParser
           · .md   → MarkdownParser
        │
        ▼
        ③ 解析文件内容为纯文本
        │
        ▼
        ④ 构建 Spring AI Document 对象
           · text: 解析后的纯文本
           · metadata: {groupId, documentId, fileName, source}
         */
        log.info("文档读取完成: documentId={}, groupId={}, rawDocuments={}",
                documentId, groupId, rawDocuments.size());
        List<Document> cleanedDocuments = textCleanupTransformer.apply(rawDocuments);
        /*
        为什么要清洗？
            原始文本： "Hello World\r\n\r\n\r\n\r\n\x00\x01Code: python\nprint('hi')"
            清洗后： "Hello World\n\nCode: python\nprint('hi')"
            脏数据会影响后续的切片质量和向量检索效果。
         */
        /*
        原始文本（可能很"脏"）
            │
            ▼
        ① 统一换行符：\r\n → \n
            │
            ▼
        ② 删除控制字符（不可见的特殊字符）
            │
            ▼
        ③ 压缩行内空白：多个空格/制表符 → 单个空格
            │
            ▼
        ④ 压缩多余空行：3个以上连续换行 → 2个
            │
            ▼
        ⑤ 保留代码块格式（
         */
        log.info("文本清洗完成: documentId={}, groupId={}, cleanedDocuments={}",
                documentId, groupId, cleanedDocuments.size());
        //预览文本落库，> 💡 **预览文本的用途**：前端文档列表页显示文档摘要，不用打开文档就能看到内容预览。
        persistPreviewText(documentId, groupId, cleanedDocuments);
        //文档切片 - Transform，> 💡 **文档切片的用途**：将长文档分割为多个语义完整的切片，便于后续的向量检索和内容匹配。
        List<Document> chunkDocuments = chunkTransformer.apply(cleanedDocuments);
        log.info("文档切片完成: documentId={}, groupId={}, chunkDocuments={}",
                documentId, groupId, chunkDocuments.size());
        //切片落库 - Load，> 💡 **切片落库的用途**：将切片持久化到数据库，便于后续的向量检索和内容匹配。
        /*
        ① 校验 documentId 和 groupId
        ② 将 Spring AI Document 转换为 DocumentChunkEntity
            · chunkIndex: 切片序号（0, 1, 2, ...）
            · chunkText: 切片文本
            · chunkSummary: 摘要（前120字符 + "..."）
            · charStart/charEnd: 原文位置
            · metadataJson: 元数据 JSON
        ③ 删除旧切片（如果有）
        ④ 批量插入数据库（分批，避免 SQL 超长）
        ⑤ 回填自增主键 ID
        返回持久化后的切片列表（含 ID）
         */
        List<DocumentChunkEntity> chunks =
                chunkService.saveChunkDocuments(documentId, groupId, chunkDocuments);
        log.info("切片落库完成: documentId={}, groupId={}, persistedChunks={}",
                documentId, groupId, chunks.size());
        //向量写入 - Load，> 💡 **向量写入的用途**：将切片的文本转换为向量，便于后续的向量检索和内容匹配。
        /*
        ① 将 DocumentChunkEntity 转换为 Spring AI Document
            · text: 切片文本
            · metadata: {groupId, documentId, chunkId, chunkIndex, fileName}
        ② 删除旧的向量（如果有）
        ③ 分批写入向量库
            · 每批 9 条（默认）
            · 调用 AI 模型生成向量（Embedding）
            · 存入向量数据库（pgvector）
         */
        vectorService.ingestChunks(chunks);
        log.info("向量写入完成: documentId={}, groupId={}, vectorChunks={}",
                documentId, groupId, chunks.size());
    }

    /**
     * 根据文档 ID 和群组 ID 查询文档实体。
     *
     * @param documentId 文档 ID
     * @param groupId    群组 ID
     * @return 查询到的文档实体
     * @throws BusinessException 当文档不存在时抛出
     */
    private DocumentEntity findDocument(Long documentId, Long groupId) {
        DocumentEntity documentEntity = documentMapper.selectByIdAndGroupId(documentId, groupId);
        if (documentEntity == null) {
            throw new BusinessException(DOCUMENT_NOT_FOUND_MESSAGE);
        }
        return documentEntity;
    }

    /**
     * 将清洗后文档的预览文本写入数据库。
     *
     * <p>合并所有清洗后文档的文本内容，截取前 {@value #PREVIEW_MAX_LENGTH} 个字符作为预览。
     * 更新失败时（影响行数为 0）抛出业务异常。</p>
     *
     * @param documentId       文档 ID
     * @param groupId          群组 ID
     * @param cleanedDocuments 清洗后的 Spring AI Document 列表
     * @throws BusinessException 当预览写入失败（影响行数为 0）时抛出
     */
    private void persistPreviewText(Long documentId, Long groupId, List<Document> cleanedDocuments) {
        //// ① 合并所有文档的文本
        String previewText = cleanedDocuments.stream()
                .map(Document::getText)// 提取文本
                .filter(text -> text != null && !text.isBlank())// 过滤空文本
                .reduce((left, right) -> left + "\n" + right)
                .map(String::trim)
                .map(this::truncatePreviewText)
                .orElse(null);
        // ② 更新到数据库
        int updated = documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                .eq(DocumentEntity::getId, documentId)
                .eq(DocumentEntity::getGroupId, groupId)
                .set(DocumentEntity::getPreviewText, previewText)
        );
        // ③ 校验更新成功
        if (updated == 0) {
            throw new BusinessException("文档预览写入失败");
        }
    }

    /**
     * 截断文本为预览长度，超出部分直接丢弃。
     *
     * @param previewText 原始预览文本
     * @return 截断后的预览文本，最多 {@value #PREVIEW_MAX_LENGTH} 个字符
     */
    private String truncatePreviewText(String previewText) {
        if (previewText.length() <= PREVIEW_MAX_LENGTH) {
            return previewText;
        }
        return previewText.substring(0, PREVIEW_MAX_LENGTH);
    }
}
