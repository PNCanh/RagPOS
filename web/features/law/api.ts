import { api } from "@/lib/api";
import type { AskResult, Conversation, ConversationDetail, DocumentCategory, StoreDocument } from "@/types/law";

function query(params: Record<string, string | undefined>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== "") search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : "";
}

export const lawApi = {
  conversations: () => api.get<Conversation[]>("/api/law/conversations"),
  createConversation: () => api.post<Conversation>("/api/law/conversations"),
  conversation: (conversationId: string) => api.get<ConversationDetail>(`/api/law/conversations/${conversationId}`),
  ask: (conversationId: string, content: string) =>
    api.post<AskResult>(`/api/law/conversations/${conversationId}/messages`, { content }),
  storeDocuments: () => api.get<StoreDocument[]>("/api/knowledge/documents"),
  uploadStoreDocument: (file: File, category: DocumentCategory) =>
    api.post<StoreDocument>(`/api/knowledge/documents${query({ fileName: file.name, category })}`, undefined, {
      raw: { body: file, contentType: "application/octet-stream" },
    }),
  deleteStoreDocument: (documentId: string) => api.delete<void>(`/api/knowledge/documents/${documentId}`),
};
