import { api } from "@/lib/api";
import type {
  AskResult,
  Conversation,
  ConversationDetail,
  DocumentDetail,
  LegalDocument,
  NodeDetail,
  SearchResult,
} from "@/types/law";

export type LawFilters = { type?: string; field?: string; status?: string };

function query(params: Record<string, string | number | undefined>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== "") search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : "";
}

export const lawApi = {
  documents: (q: string, filters: LawFilters) => api.get<LegalDocument[]>(`/api/law/documents${query({ q, ...filters })}`),
  document: (documentId: string) => api.get<DocumentDetail>(`/api/law/documents/${documentId}`),
  node: (nodeId: string) => api.get<NodeDetail>(`/api/law/nodes/${nodeId}`),
  search: (q: string, filters: LawFilters, limit = 20) =>
    api.get<SearchResult>(`/api/law/search${query({ q, ...filters, limit })}`),
  conversations: () => api.get<Conversation[]>("/api/law/conversations"),
  createConversation: () => api.post<Conversation>("/api/law/conversations"),
  conversation: (conversationId: string) => api.get<ConversationDetail>(`/api/law/conversations/${conversationId}`),
  ask: (conversationId: string, content: string) =>
    api.post<AskResult>(`/api/law/conversations/${conversationId}/messages`, { content }),
};
