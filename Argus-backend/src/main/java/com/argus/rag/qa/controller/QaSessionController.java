package com.argus.rag.qa.controller;

import com.argus.rag.auth.CurrentUserService;
import com.argus.rag.common.api.ApiResponse;
import com.argus.rag.common.exception.BusinessException;
import com.argus.rag.common.log.OperationLog;
import com.argus.rag.qa.model.dto.AskInSessionRequest;
import com.argus.rag.qa.model.dto.CreateQaSessionRequest;
import com.argus.rag.qa.model.dto.UpdateQaSessionRequest;
import com.argus.rag.qa.model.enums.QaSessionStatus;
import com.argus.rag.qa.model.vo.AskQuestionResponse;
import com.argus.rag.qa.model.vo.QaSessionDetailVO;
import com.argus.rag.qa.model.vo.QaSessionListItemVO;
import com.argus.rag.qa.service.QaChatService;
import com.argus.rag.qa.service.QaService;
import com.argus.rag.qa.service.QaSessionService;
import com.argus.rag.qa.support.CitationAssembler;
import com.argus.rag.qa.support.EvidenceOverviewAssembler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * QA 会话控制器。
 * <p>
 * 提供知识库问答的多轮会话能力：会话的创建、列表、详情、重命名、归档、软删除，
 * 以及在会话内提问（同步 + SSE 流式）。会话 CRUD 返回统一 {@link ApiResponse}，
 * 提问接口返回 {@link AskQuestionResponse} / {@link SseEmitter}，与现有 QA 接口风格一致。
 * </p>
 */
@RestController
@RequestMapping("/api/qa/sessions")
@OperationLog
public class QaSessionController {

    private static final Logger log = LoggerFactory.getLogger(QaSessionController.class);
    private static final long SSE_TIMEOUT_MS = 300_000L;

    private final QaSessionService qaSessionService;
    private final QaService qaService;
    private final CurrentUserService currentUserService;
    private final CitationAssembler citationAssembler;
    private final EvidenceOverviewAssembler evidenceOverviewAssembler;

    public QaSessionController(
            QaSessionService qaSessionService,
            QaService qaService,
            CurrentUserService currentUserService,
            CitationAssembler citationAssembler,
            EvidenceOverviewAssembler evidenceOverviewAssembler) {
        this.qaSessionService = qaSessionService;
        this.qaService = qaService;
        this.currentUserService = currentUserService;
        this.citationAssembler = citationAssembler;
        this.evidenceOverviewAssembler = evidenceOverviewAssembler;
    }

    /** 列出当前用户的 QA 会话，可按群组和状态过滤。 */
    @GetMapping
    public ApiResponse<List<QaSessionListItemVO>> listSessions(
            @RequestParam(required = false) Long groupId,
            @RequestParam(required = false) String status) {
        Long userId = currentUserService.getRequiredCurrentUser().userId();
        List<QaSessionListItemVO> sessions = qaSessionService.listSessions(userId, groupId, parseStatus(status));
        return ApiResponse.success(sessions);
    }

    /** 创建空会话（指定群组）。 */
    @PostMapping
    public ApiResponse<QaSessionDetailVO> createSession(
            @Valid @RequestBody CreateQaSessionRequest request) {
        Long userId = currentUserService.getRequiredCurrentUser().userId();
        QaSessionDetailVO session = qaSessionService.createSession(userId, request.getGroupId());
        return ApiResponse.success(session);
    }

    /** 查询会话详情（含消息列表）。 */
    @GetMapping("/{sessionId}")
    public ApiResponse<QaSessionDetailVO> getSessionDetail(@PathVariable Long sessionId) {
        Long userId = currentUserService.getRequiredCurrentUser().userId();
        QaSessionDetailVO session = qaSessionService.getSessionDetail(userId, sessionId);
        return ApiResponse.success(session);
    }

    /** 重命名 / 归档会话。 */
    @PatchMapping("/{sessionId}")
    public ApiResponse<QaSessionDetailVO> updateSession(
            @PathVariable Long sessionId,
            @Valid @RequestBody UpdateQaSessionRequest request) {
        Long userId = currentUserService.getRequiredCurrentUser().userId();
        QaSessionDetailVO session = qaSessionService.updateSession(
                userId, sessionId, request.getTitle(), parseStatus(request.getStatus()));
        return ApiResponse.success(session);
    }

    /** 软删除会话。 */
    @DeleteMapping("/{sessionId}")
    public ApiResponse<Void> deleteSession(@PathVariable Long sessionId) {
        Long userId = currentUserService.getRequiredCurrentUser().userId();
        qaSessionService.deleteSession(userId, sessionId);
        return ApiResponse.success(null);
    }

    /** 在会话内提问（同步）。 */
    @PostMapping("/{sessionId}/ask")
    public AskQuestionResponse askInSession(
            @PathVariable Long sessionId,
            @Valid @RequestBody AskInSessionRequest request,
            HttpServletRequest httpRequest) {
        return qaService.askInSession(httpRequest, sessionId, request.getQuestion());
    }

    /** 在会话内提问（SSE 流式）。 */
    @PostMapping("/{sessionId}/stream-ask")
    public SseEmitter streamAskInSession(
            @PathVariable Long sessionId,
            @Valid @RequestBody AskInSessionRequest request,
            HttpServletRequest httpRequest) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        emitter.onCompletion(() -> log.debug("QA 会话 SSE 连接正常完成"));
        emitter.onTimeout(() -> log.warn("QA 会话 SSE 连接超时"));
        emitter.onError(error -> log.error("QA 会话 SSE 连接异常", error));

        try {
            QaChatService.StreamContext streamContext = qaService.askStreamInSession(
                    httpRequest, sessionId, request.getQuestion());

            streamContext.tokenStream()
                    .doOnNext(token -> {
                        try {
                            emitter.send(SseEmitter.event().name("token").data(token));
                        } catch (IOException e) {
                            throw new RuntimeException("SSE 发送 token 失败", e);
                        }
                    })
                    .doOnComplete(() -> {
                        try {
                            List<AskQuestionResponse.Citation> citations = citationAssembler
                                    .assembleDocuments(streamContext.documents());
                            if (!citations.isEmpty()) {
                                emitter.send(SseEmitter.event().name("citations").data(citations));
                            }
                            AskQuestionResponse.EvidenceOverview evidenceOverview = evidenceOverviewAssembler
                                    .assemble(streamContext.documents());
                            if (evidenceOverview != null) {
                                emitter.send(SseEmitter.event().name("evidence-overview").data(evidenceOverview));
                            }
                            Long recordId = streamContext.recordId();
                            if (recordId != null) {
                                emitter.send(SseEmitter.event().name("record").data(Map.of("recordId", recordId)));
                            }
                            emitter.complete();
                        } catch (IOException e) {
                            log.error("QA 会话 SSE 发送 citations 失败", e);
                            emitter.completeWithError(e);
                        }
                    })
                    .doOnError(error -> {
                        log.error("QA 会话流式问答 token 流异常", error);
                        try {
                            String message = error.getMessage() != null
                                    ? error.getMessage()
                                    : "流式问答服务内部错误";
                            emitter.send(SseEmitter.event().name("error").data(Map.of("message", message)));
                            emitter.complete();
                        } catch (IOException e) {
                            emitter.completeWithError(e);
                        }
                    })
                    .subscribe();
        } catch (Exception e) {
            log.error("QA 会话流式问答初始化失败", e);
            try {
                String message = e.getMessage() != null ? e.getMessage() : "请求处理失败";
                emitter.send(SseEmitter.event().name("error").data(Map.of("message", message)));
                emitter.complete();
            } catch (IOException ex) {
                emitter.completeWithError(ex);
            }
        }

        return emitter;
    }

    private QaSessionStatus parseStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }
        try {
            return QaSessionStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException("会话状态非法");
        }
    }
}
