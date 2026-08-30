<script setup lang="ts">
import { ref, computed, watch, onMounted } from 'vue'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { fetchGroups } from '@/api/group'
import {
  createQaSession,
  deleteQaSession,
  getQaSession,
  listQaSessions,
  streamAskInSession,
  type CitationItem,
  type EvidenceOverview,
  type QaMessageItem,
  type QaSessionDetail,
  type QaSessionListItem,
} from '@/api/qa'
import { extractApiError } from '@/api/http'
import type { DocumentItem } from '@/api/document'
import DocumentPreviewModal from '@/components/DocumentPreviewModal.vue'
import QaSidebar from './components/QaSidebar.vue'
import QaTranscript from './components/QaTranscript.vue'
import QaComposer from './components/QaComposer.vue'
import QaEmptyHero from './components/QaEmptyHero.vue'
import { useQaSessions, type QaMessage, type QaSession } from './composables/useQaSessions'

const appStore = useAppStore()
const authStore = useAuthStore()
const {
  sessions,
  activeSession,
  activeSessionId,
  addSession,
  selectSession,
  deleteSession,
  appendMessage,
  updateMessage,
  uid,
} = useQaSessions()

// ── Group state ──
const groupsLoading = ref(false)
const groupsError = ref('')
const selectedGroupId = ref<number | null>(appStore.currentGroupId)

const selectedGroupName = computed(() => {
  const g = appStore.visibleGroups.find((x) => x.groupId === selectedGroupId.value)
  return g?.groupName ?? ''
})

const hasGroup = computed(() => selectedGroupId.value !== null)

async function loadGroups() {
  groupsLoading.value = true
  groupsError.value = ''
  try {
    const result = await fetchGroups()
    appStore.applyGroupQueryResult(result)
    if (selectedGroupId.value === null || !appStore.visibleGroups.some((g) => g.groupId === selectedGroupId.value)) {
      selectedGroupId.value = appStore.currentGroupId ?? appStore.visibleGroups[0]?.groupId ?? null
    }
    await loadHistoryForSelectedGroup()
  } catch (err) {
    groupsError.value = extractApiError(err, '加载群组失败')
  } finally {
    groupsLoading.value = false
  }
}

watch(selectedGroupId, (v) => {
  appStore.setCurrentGroupId(v)
  loadHistoryForSelectedGroup()
})

// ── Ask flow ──
const asking = ref(false)
const historyLoading = ref(false)
const historyError = ref('')
let historyRequestSeq = 0

function timestampOf(value: string): number {
  const time = Date.parse(value)
  return Number.isFinite(time) ? time : Date.now()
}

function groupNameOf(groupId: number | null): string {
  if (groupId === null) return ''
  return appStore.visibleGroups.find((group) => group.groupId === groupId)?.groupName ?? selectedGroupName.value
}

function buildSessionFromListItem(item: QaSessionListItem): QaSession {
  const time = item.lastMessageAt ? timestampOf(item.lastMessageAt) : Date.now()
  return {
    id: item.sessionId,
    title: item.title,
    groupId: item.groupId,
    groupName: groupNameOf(item.groupId),
    messages: [],
    createdAt: time,
    updatedAt: time,
    hydrated: false,
  }
}

function buildSessionFromDetail(detail: QaSessionDetail): QaSession {
  const time = detail.lastMessageAt ? timestampOf(detail.lastMessageAt) : Date.now()
  return {
    id: detail.sessionId,
    title: detail.title,
    groupId: detail.groupId,
    groupName: groupNameOf(detail.groupId),
    messages: detail.messages.map(buildMessageFromItem),
    createdAt: timestampOf(detail.createdAt),
    updatedAt: time,
    hydrated: true,
  }
}

function buildMessageFromItem(item: QaMessageItem): QaMessage {
  const isUser = item.role === 'USER'
  return {
    id: `qa-msg-${item.messageId}`,
    role: isUser ? 'user' : 'assistant',
    content: item.content,
    createdAt: timestampOf(item.createdAt),
    recordId: item.recordId,
  }
}

async function hydrateSession(sessionId: number) {
  try {
    const detail = await getQaSession(sessionId)
    const session = sessions.value.find((s) => s.id === sessionId)
    if (!session) return
    session.messages = detail.messages.map(buildMessageFromItem)
    session.hydrated = true
  } catch (err) {
    historyError.value = extractApiError(err, '加载会话详情失败')
  }
}

async function loadHistoryForSelectedGroup() {
  if (!authStore.accessToken || selectedGroupId.value === null) {
    sessions.value = []
    activeSessionId.value = null
    return
  }
  const requestSeq = ++historyRequestSeq
  historyLoading.value = true
  historyError.value = ''
  try {
    const items = await listQaSessions({ groupId: selectedGroupId.value })
    if (requestSeq !== historyRequestSeq) return
    sessions.value = items.map(buildSessionFromListItem)
    activeSessionId.value = sessions.value[0]?.id ?? null
    if (activeSessionId.value !== null) {
      await hydrateSession(activeSessionId.value)
    }
  } catch (err) {
    historyError.value = extractApiError(err, '加载历史会话失败')
  } finally {
    if (requestSeq === historyRequestSeq) {
      historyLoading.value = false
    }
  }
}

async function ensureSessionForAsk(): Promise<number> {
  if (activeSession.value && activeSession.value.groupId === selectedGroupId.value) {
    return activeSession.value.id
  }
  const detail = await createQaSession(selectedGroupId.value!)
  const session = buildSessionFromDetail(detail)
  addSession(session)
  return session.id
}

async function handleAsk(text: string) {
  if (!text.trim() || selectedGroupId.value === null || asking.value) return
  if (!authStore.accessToken) {
    console.warn('No access token; cannot stream.')
    return
  }

  let sessionId: number
  try {
    sessionId = await ensureSessionForAsk()
  } catch (err) {
    historyError.value = extractApiError(err, '创建会话失败')
    return
  }

  const now = Date.now()

  appendMessage(sessionId, {
    id: uid(),
    role: 'user',
    content: text,
    createdAt: now,
  })

  const assistantId = uid()
  appendMessage(sessionId, {
    id: assistantId,
    role: 'assistant',
    content: '',
    createdAt: Date.now(),
    pending: true,
  })

  asking.value = true
  let citationsReceived = false
  let recordId: number | null = null
  try {
    let streamedContent = ''

    await streamAskInSession(sessionId, text, authStore.accessToken!, {
      onToken(token: string) {
        streamedContent += token
        updateMessage(sessionId, assistantId, {
          content: streamedContent,
          pending: true,
        })
      },
      onCitations(citations: CitationItem[]) {
        citationsReceived = true
        updateMessage(sessionId, assistantId, {
          content: streamedContent,
          pending: false,
          answered: citations.length > 0 || streamedContent.length > 0,
          reasonCode: null,
          reasonMessage: null,
          citations,
        })
      },
      onEvidenceOverview(overview: EvidenceOverview | null) {
        updateMessage(sessionId, assistantId, {
          evidenceOverview: overview,
        })
      },
      onError(message: string) {
        updateMessage(sessionId, assistantId, {
          content: streamedContent,
          pending: false,
          answered: false,
          reasonCode: 'STREAM_ERROR',
          reasonMessage: message,
          citations: [],
          evidenceOverview: null,
        })
      },
      onRecord(id: number) {
        recordId = id
        updateMessage(sessionId, assistantId, {
          recordId: id,
        })
      },
    })

    if (!citationsReceived) {
      updateMessage(sessionId, assistantId, {
        content: streamedContent,
        pending: false,
        answered: streamedContent.length > 0,
        reasonCode: null,
        reasonMessage: null,
        citations: [],
        evidenceOverview: null,
        recordId,
      })
    }
  } catch (err) {
    updateMessage(sessionId, assistantId, {
      content: '',
      pending: false,
      answered: false,
      reasonCode: 'REQUEST_FAILED',
      reasonMessage: extractApiError(err, '请求失败，请稍后再试'),
      citations: [],
      evidenceOverview: null,
    })
  } finally {
    asking.value = false
  }
}

async function handleNewChat() {
  if (selectedGroupId.value === null) return
  try {
    const detail = await createQaSession(selectedGroupId.value)
    addSession(buildSessionFromDetail(detail))
  } catch (err) {
    historyError.value = extractApiError(err, '新建会话失败')
  }
}

function handleSelectSession(sessionId: number) {
  selectSession(sessionId)
  const session = sessions.value.find((s) => s.id === sessionId)
  if (session && !session.hydrated) {
    hydrateSession(sessionId)
  }
}

async function handleDeleteSession(sessionId: number) {
  try {
    await deleteQaSession(sessionId)
    deleteSession(sessionId)
  } catch (err) {
    historyError.value = extractApiError(err, '删除会话失败')
  }
}

const composerRef = ref<InstanceType<typeof QaComposer> | null>(null)

function handleStarterPick(prompt: string) {
  composerRef.value?.setText(prompt)
}

// ── Citation preview bridge ──
const previewVisible = ref(false)
const previewDocument = ref<DocumentItem | null>(null)

function openCitation(c: CitationItem) {
  if (c.documentId === null) return
  const groupId = activeSession.value?.groupId ?? selectedGroupId.value
  if (groupId === null) return
  const fileExt = extractExt(c.fileName)
  previewDocument.value = {
    documentId: c.documentId,
    groupId,
    fileName: c.fileName,
    fileExt,
    contentType: null,
    fileSize: 0,
    status: 'READY',
    failureReason: null,
    uploadedAt: '',
    uploaderUserId: null,
    uploaderDisplayName: null,
    uploaderUserCode: null,
    previewText: c.snippet,
  }
  previewVisible.value = true
}

function extractExt(fileName: string): string | null {
  const idx = fileName.lastIndexOf('.')
  if (idx < 0) return null
  return fileName.slice(idx + 1).toLowerCase()
}

// ── Lifecycle ──
onMounted(() => {
  if (appStore.visibleGroups.length === 0) {
    loadGroups()
  } else if (selectedGroupId.value === null) {
    selectedGroupId.value = appStore.visibleGroups[0]?.groupId ?? null
  } else {
    loadHistoryForSelectedGroup()
  }
})
</script>

<template>
  <div class="qa-page">
    <QaSidebar
      v-model:selected-group-id="selectedGroupId"
      :groups="appStore.visibleGroups"
      :groups-loading="groupsLoading"
      :history-loading="historyLoading"
      :history-error="historyError"
      :sessions="sessions"
      :active-session-id="activeSessionId"
      @new-chat="handleNewChat"
      @select-session="handleSelectSession"
      @delete-session="handleDeleteSession"
    />

    <main class="qa-page__main">
      <template v-if="activeSession && activeSession.messages.length > 0">
        <QaTranscript
          :messages="activeSession.messages"
          :session-id="activeSession.id"
          :group-name="activeSession.groupName"
          @inspect-citation="openCitation"
        />
      </template>
      <template v-else>
        <QaEmptyHero
          :group-name="selectedGroupName"
          :has-group="hasGroup"
          @pick="handleStarterPick"
        />
      </template>

      <QaComposer
        ref="composerRef"
        :disabled="!hasGroup"
        :loading="asking"
        :group-name="selectedGroupName"
        @submit="handleAsk"
      />
    </main>

    <DocumentPreviewModal
      :visible="previewVisible"
      :document="previewDocument"
      @update:visible="(v: boolean) => (previewVisible = v)"
    />
  </div>
</template>

<style scoped>
.qa-page {
  display: flex;
  height: 100%;
  min-height: 560px;
  background: #fff;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-lg);
  overflow: hidden;
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.03);
}

.qa-page__main {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  position: relative;
}

@media (max-width: 900px) {
  .qa-page {
    flex-direction: column;
    height: auto;
    min-height: 100vh;
    border-radius: 0;
  }
}
</style>
