package com.argus.rag.qa.service;

import com.argus.rag.common.exception.BusinessException;
import com.argus.rag.group.service.GroupMembershipService;
import com.argus.rag.qa.mapper.QaSessionMapper;
import com.argus.rag.qa.model.entity.QaSessionEntity;
import com.argus.rag.qa.model.enums.QaSessionStatus;
import com.argus.rag.qa.model.vo.QaMessageVO;
import com.argus.rag.qa.model.vo.QaSessionDetailVO;
import com.argus.rag.qa.model.vo.QaSessionListItemVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * QA 会话生命周期服务。
 * <p>
 * 负责会话的创建、列表、详情、重命名、归档、软删除，以及消息活动带来的
 * lastMessageAt / messageCount 维护和首条消息自动命名。
 * </p>
 */
@Service
public class QaSessionService {

    private static final String DEFAULT_TITLE = "新的问答";
    private static final int MAX_TITLE_LENGTH = 24;

    private final QaSessionMapper qaSessionMapper;
    private final QaConversationService qaConversationService;
    private final GroupMembershipService groupMembershipService;

    public QaSessionService(
            QaSessionMapper qaSessionMapper,
            QaConversationService qaConversationService,
            GroupMembershipService groupMembershipService
    ) {
        this.qaSessionMapper = qaSessionMapper;
        this.qaConversationService = qaConversationService;
        this.groupMembershipService = groupMembershipService;
    }

    /** 创建会话，校验当前用户是目标群组成员。 */
    @Transactional
    public QaSessionDetailVO createSession(Long userId, Long groupId) {
        groupMembershipService.requireGroupReadable(groupId);
        LocalDateTime now = LocalDateTime.now();
        QaSessionEntity session = new QaSessionEntity();
        session.setUserId(userId);
        session.setGroupId(groupId);
        session.setTitle(DEFAULT_TITLE);
        session.setStatus(QaSessionStatus.ACTIVE);
        session.setMessageCount(0);
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        qaSessionMapper.insert(session);
        return toDetailVO(session, List.of());
    }

    /** 列出当前用户的会话，可按群组和状态过滤，默认排除软删除。 */
    public List<QaSessionListItemVO> listSessions(Long userId, Long groupId, QaSessionStatus status) {
        LambdaQueryWrapper<QaSessionEntity> wrapper = new LambdaQueryWrapper<QaSessionEntity>()
                .eq(QaSessionEntity::getUserId, userId)
                .eq(groupId != null, QaSessionEntity::getGroupId, groupId)
                .eq(status != null, QaSessionEntity::getStatus, status)
                .ne(status == null, QaSessionEntity::getStatus, QaSessionStatus.DELETED)
                .orderByDesc(QaSessionEntity::getLastMessageAt)
                .orderByDesc(QaSessionEntity::getId);
        return qaSessionMapper.selectList(wrapper).stream().map(this::toListItemVO).toList();
    }

    /** 查询会话详情（含消息列表）。 */
    public QaSessionDetailVO getSessionDetail(Long userId, Long sessionId) {
        QaSessionEntity session = requireSessionOwner(userId, sessionId);
        List<QaMessageVO> messages = qaConversationService.listMessages(sessionId);
        return toDetailVO(session, messages);
    }

    /** 重命名 / 归档会话，title 和 status 至少传一个。 */
    @Transactional
    public QaSessionDetailVO updateSession(Long userId, Long sessionId, String title, QaSessionStatus status) {
        QaSessionEntity session = requireSessionOwner(userId, sessionId);
        boolean changed = false;
        if (StringUtils.hasText(title) && !title.trim().equals(session.getTitle())) {
            session.setTitle(title.trim());
            changed = true;
        }
        if (status != null && status != session.getStatus()) {
            session.setStatus(status);
            changed = true;
        }
        if (changed) {
            session.setUpdatedAt(LocalDateTime.now());
            qaSessionMapper.updateById(session);
        }
        List<QaMessageVO> messages = qaConversationService.listMessages(sessionId);
        return toDetailVO(session, messages);
    }

    /** 软删除会话（status = DELETED）。 */
    @Transactional
    public void deleteSession(Long userId, Long sessionId) {
        QaSessionEntity session = requireSessionOwner(userId, sessionId);
        session.setStatus(QaSessionStatus.DELETED);
        session.setUpdatedAt(LocalDateTime.now());
        qaSessionMapper.updateById(session);
    }

    /** 归属校验：会话存在且属于当前用户，否则抛异常。 */
    public QaSessionEntity requireSessionOwner(Long userId, Long sessionId) {
        QaSessionEntity session = qaSessionMapper.selectById(sessionId);
        if (session == null || !session.getUserId().equals(userId)) {
            throw new BusinessException("会话不存在");
        }
        return session;
    }

    /** 记录一次问答活动：刷新 lastMessageAt、messageCount+1、首条消息自动命名。 */
    @Transactional
    public void recordMessageActivity(Long userId, Long sessionId, String firstUserMessage) {
        QaSessionEntity session = requireSessionOwner(userId, sessionId);
        LocalDateTime now = LocalDateTime.now();
        session.setLastMessageAt(now);
        session.setMessageCount((session.getMessageCount() == null ? 0 : session.getMessageCount()) + 1);
        session.setUpdatedAt(now);
        if (isDefaultTitle(session.getTitle()) && StringUtils.hasText(firstUserMessage)) {
            session.setTitle(truncateTitle(firstUserMessage));
        }
        qaSessionMapper.updateById(session);
    }

    private boolean isDefaultTitle(String title) {
        return title == null || DEFAULT_TITLE.equals(title);
    }

    private String truncateTitle(String message) {
        String normalized = message.replaceAll("\\s+", " ").trim();
        return normalized.length() <= MAX_TITLE_LENGTH ? normalized : normalized.substring(0, MAX_TITLE_LENGTH);
    }

    private QaSessionListItemVO toListItemVO(QaSessionEntity session) {
        return new QaSessionListItemVO(
                session.getId(),
                session.getTitle(),
                session.getGroupId(),
                session.getStatus(),
                session.getLastMessageAt(),
                session.getMessageCount()
        );
    }

    private QaSessionDetailVO toDetailVO(QaSessionEntity session, List<QaMessageVO> messages) {
        return new QaSessionDetailVO(
                session.getId(),
                session.getTitle(),
                session.getGroupId(),
                session.getStatus(),
                session.getLastMessageAt(),
                session.getMessageCount(),
                session.getCreatedAt(),
                session.getUpdatedAt(),
                messages
        );
    }
}
