import { ref, reactive } from 'vue'
import {
  initDocumentUpload,
  uploadDocumentChunk,
  completeDocumentUpload,
} from '@/api/document'

// MinIO composeObject（S3 multipart upload）要求非最后一个分片必须 >= 5MB，
// 分片大小不能低于 5MB，否则合并会报 "size must be greater than 5242880"
const CHUNK_SIZE = 5 * 1024 * 1024 // 5MB per chunk

export function useChunkedUpload() {
  const isUploading = ref(false)
  const progress = ref(0)
  const error = ref('')
  const stage = ref<'hashing' | 'init' | 'uploading' | 'completing' | null>(null)
  const hashingProgress = ref('')
  const chunkProgress = reactive({ uploaded: 0, total: 0 })

  let abortController: AbortController | null = null

  async function uploadFile(file: File, groupId: number) {
    isUploading.value = true
    error.value = ''
    progress.value = 0
    abortController = new AbortController()

    try {
      // Step 1: Hash the file (SHA-256 via Web Crypto)
      stage.value = 'hashing'
      let lastHashProgress = 0
      const arrayBuffer = await readFileInChunks(file, (pct) => {
        lastHashProgress = pct
        hashingProgress.value = `正在计算文件指纹... ${pct}%`
      })

      hashingProgress.value = '正在计算文件指纹...'
      const hashBytes = await crypto.subtle.digest('SHA-256', arrayBuffer)
      const fileHash = Array.from(new Uint8Array(hashBytes))
        .map(b => b.toString(16).padStart(2, '0'))
        .join('')

      // Step 2: Init upload session
      stage.value = 'init'
      const chunkCount = Math.ceil(file.size / CHUNK_SIZE)
      const initRes = await initDocumentUpload({
        groupId,
        fileName: file.name,
        fileSize: file.size,
        fileHash,
        chunkSize: CHUNK_SIZE,
        contentType: file.type || 'application/octet-stream',
        chunkCount,
      })

      // Instant upload (dedup)
      if (initRes.instantUpload) {
        progress.value = 100
        return
      }

      const uploadId = initRes.uploadId!

      // Step 3: Upload chunks
      stage.value = 'uploading'
      chunkProgress.total = chunkCount
      chunkProgress.uploaded = initRes.uploadedChunks?.length ?? 0

      const uploadedSet = new Set<number>(initRes.uploadedChunks ?? [])

      for (let i = 0; i < chunkCount; i++) {
        if (abortController.signal.aborted) throw new Error('上传已取消')
        if (uploadedSet.has(i)) continue

        const start = i * CHUNK_SIZE
        const end = Math.min(start + CHUNK_SIZE, file.size)
        const blob = file.slice(start, end)

        const chunkBytes = await blob.arrayBuffer()
        const chunkHashBytes = await crypto.subtle.digest('SHA-256', chunkBytes)
        const chunkHash = Array.from(new Uint8Array(chunkHashBytes))
          .map(b => b.toString(16).padStart(2, '0'))
          .join('')

        await uploadDocumentChunk({
          uploadId,
          chunkIndex: i,
          chunkHash,
          chunk: blob,
        })

        chunkProgress.uploaded = i + 1
        progress.value = Math.round(((i + 1) / chunkCount) * 90)
      }

      // Step 4: Complete upload
      stage.value = 'completing'
      await completeDocumentUpload(uploadId)
      progress.value = 100
    } catch (err: any) {
      if (err?.message === '上传已取消') {
        error.value = ''
      } else {
        error.value = err?.message ?? '分片上传失败'
      }
    } finally {
      isUploading.value = false
    }
  }

  function cancel() {
    abortController?.abort()
    isUploading.value = false
    stage.value = null
  }

  function reset() {
    isUploading.value = false
    progress.value = 0
    error.value = ''
    stage.value = null
    hashingProgress.value = ''
    chunkProgress.uploaded = 0
    chunkProgress.total = 0
    abortController = null
  }

  return {
    isUploading,
    progress,
    error,
    stage,
    hashingProgress,
    chunkProgress,
    uploadFile,
    cancel,
    reset,
  }
}

function readFileInChunks(
  file: File,
  onProgress: (pct: number) => void,
): Promise<ArrayBuffer> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result as ArrayBuffer)
    reader.onerror = () => reject(new Error('读取文件失败'))
    reader.onprogress = (e) => {
      if (e.lengthComputable) {
        onProgress(Math.round((e.loaded / e.total) * 100))
      }
    }
    reader.readAsArrayBuffer(file)
  })
}
