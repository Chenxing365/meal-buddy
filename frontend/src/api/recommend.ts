import { http } from '@/utils/request'
import type { DishInfo } from './dish'

export interface RecommendResponse {
  logId: string
  mode: 'slim' | 'normal' | 'indulge'
  matchReason: string
  dishes: DishInfo[]
  ruleSnapshot: Record<string, any>
  feedback: number
  createdAt: string
}

export interface AiChatMessage {
  role: 'user' | 'assistant'
  content: string
  timestamp: string
}

export interface AiChatResponse {
  reply: string
  timestamp: string
}

export function getRecommendMode() {
  return http.get<{ mode: 'slim' | 'normal' | 'indulge' }>('/api/recommend/mode')
}

export function switchRecommendMode(mode: 'slim' | 'normal' | 'indulge') {
  return http.post<string>('/api/recommend/mode', { mode })
}

// AI 推荐/对话需同步调用大模型，单独放宽前端超时，避免模型响应较慢时被误报为网络异常
const AI_TIMEOUT = 60000

export function getRecommendList() {
  return http.get<RecommendResponse>('/api/recommend/list', undefined, { timeout: AI_TIMEOUT })
}

export function submitRecommendFeedback(logId: string, feedback: number) {
  return http.post<void>('/api/recommend/feedback', { logId, feedback })
}

export function getRecommendHistory(params?: { page?: number; size?: number }) {
  return http.get<{ content: RecommendResponse[]; totalElements: number }>('/api/recommend/history', params)
}

export function chatWithAi(message: string) {
  return http.post<AiChatResponse>('/api/ai/chat', { message }, { timeout: AI_TIMEOUT })
}

export function getChatHistory() {
  return http.get<AiChatMessage[]>('/api/ai/chat/history')
}

