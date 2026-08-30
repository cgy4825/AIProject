package com.argus.rag.qa.service;

import com.argus.rag.qa.mapper.QaMessageMapper;
import com.argus.rag.qa.model.entity.QaMessageEntity;
import com.argus.rag.qa.model.enums.QaMessageRole;
import com.argus.rag.qa.model.vo.QaMessageVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * QA 会话消息读写服务。
 * <p>
 * 负责消息的保存与查询。消息本身只存展示所需的 role + content，
 * 完整回答、引用、token 用量复用 qa_records（通过 recordId 关联）。
 * </p>
 */
@Service
public class QaConversationService {

    private final QaMessageMapper qaMessageMapper;

    public QaConversationService(QaMessageMapper qaMessageMapper) {
        this.qaMessageMapper = qaMessageMapper;
    }

    /** 保存一条消息，返回回填主键后的实体。 */
    @Transactional
    public QaMessageEntity saveMessage(Long sessionId, QaMessageRole role, String content, Long recordId) {
        QaMessageEntity entity = new QaMessageEntity();
        entity.setSessionId(sessionId);
        entity.setRole(role);
        entity.setContent(content);
        entity.setRecordId(recordId);
        entity.setCreatedAt(LocalDateTime.now());
        qaMessageMapper.insert(entity);
        return entity;
    }

    /** 按创建时间正序查询会话的全部消息。 */
    public List<QaMessageVO> listMessages(Long sessionId) {
        List<QaMessageEntity> entities = qaMessageMapper.selectList(
                new LambdaQueryWrapper<QaMessageEntity>()
                        .eq(QaMessageEntity::getSessionId, sessionId)
                        .orderByAsc(QaMessageEntity::getCreatedAt)
                        .orderByAsc(QaMessageEntity::getId)
        );
        return entities.stream().map(this::toVO).toList();
    }

    private QaMessageVO toVO(QaMessageEntity entity) {
        return new QaMessageVO(
                entity.getId(),
                entity.getRole(),
                entity.getContent(),
                entity.getRecordId(),
                entity.getCreatedAt()
        );
    }
}
