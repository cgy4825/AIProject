package com.argus.rag.document.service;

import com.argus.rag.ingestion.service.DocumentIngestionAsyncService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 文档摄入事件异步监听器。
 *
 * <p>监听 {@link DocumentIngestionRequestedEvent} 事件，在事务提交后异步执行文档 ETL。
 * ETL = Extract-Transform-Load（提取-转换-加载）
 * 使用 {@link Async} 确保 ETL 不阻塞上传请求的响应返回，
 * 使用 {@link TransactionalEventListener} 的 AFTER_COMMIT 阶段确保只有在
 * 数据库事务成功提交后才触发 ETL。
 *
 * @author Argus-RAG Team
 * @since 1.0.0
 */
@Component
@Slf4j
public class DocumentIngestionAsyncListener {
    /*
    原始文档（PDF/Word/TXT）
    │
    ▼
    ① Extract（提取）— 从文件中提取纯文本
    │
    ▼
    ② Transform（转换）— 把文本切成小块，每块生成向量
    │
    ▼
    ③ Load（加载）— 把文本块和向量存入数据库
    │
    ▼
    文档可以被 AI 检索和问答了！
    这个过程很耗时（可能要几秒到几分钟），不能让用户等着。所以需要异步执行。
     */
    /** 异步 ETL 执行服务 */
    private final DocumentIngestionAsyncService documentIngestionAsyncService;

    /**
     * 构造异步监听器，注入 ETL 服务。
     *
     * @param documentIngestionAsyncService 异步 ETL 服务
     */
    public DocumentIngestionAsyncListener(DocumentIngestionAsyncService documentIngestionAsyncService) {
        this.documentIngestionAsyncService = documentIngestionAsyncService;
    }

    /**
     * 处理文档摄入请求事件。
     *
     * <p>在原始事务提交后异步执行，确保此时文档记录已在数据库可见。
     * 若 ETL 失败，由 {@link DocumentIngestionAsyncService#recover} 进行兜底。
     *
     * @param event 文档摄入请求事件（包含 documentId 和 groupId）
     */
    @Async//在单独的线程中执行这个方法
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)//只在数据库事务成功提交后才触发
    public void handle(DocumentIngestionRequestedEvent event) {
        log.info("收到文档异步ETL事件(事务已提交): documentId={}, groupId={}", event.documentId(), event.groupId());
        documentIngestionAsyncService.ingestDocument(event.documentId(), event.groupId());
    }
    /*
    时间线 ──────────────────────────────────────────────────────────→
    DocumentUploadService.completeUpload()
        │
        ├─ ① 合并分片到对象存储
        ├─ ② 插入文档记录到数据库
        ├─ ③ publishEvent(DocumentIngestionRequestedEvent)  ← 发布事件
        │       │
        │       │  如果没有 AFTER_COMMIT：
        │       │  事件立即触发 → 监听器去查文档 → 事务还没提交 → 查不到！❌
        │       │
        │       │  有了 AFTER_COMMIT：
        │       │  等事务提交后再触发 → 文档已经在数据库里了 ✅
        │       │
        ├─ ④ 更新会话状态为 COMPLETED
        │
        └─ ⑤ 事务提交 ← 此时才触发监听器
                │
                ▼
        DocumentIngestionAsyncListener.handle()
            │
            └─ 查询文档 → 一定能查到 ✅

       没有 @Async（同步）：
            用户上传文档 → 等待 ETL 完成（30秒）→ 返回响应
            用户：怎么这么慢？？？

        有 @Async（异步）：
            用户上传文档 → 立即返回响应
                            ↓
                      后台线程执行 ETL（30秒）
            用户：秒返回！体验很好 👍
     */
}
