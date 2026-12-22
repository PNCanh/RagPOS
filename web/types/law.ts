/** Shapes returned by rag-service (`/api/law/conversations`, `/api/knowledge/documents`). */

/** Assistant (`/api/law/conversations`, SRS 2.2.5.2). */
export type AnswerStatus = "ANSWERED" | "NO_EVIDENCE" | "OUT_OF_SCOPE";

export type Conversation = {
  conversationId: string;
  title: string | null;
  status: "ACTIVE" | "CLOSED";
  messageCount: number;
  createdAt: string;
  updatedAt: string;
};

export type CitationKind = "DOCUMENT" | "DATA" | "LAW";

/** LAW: văn bản pháp luật, STORE: tài liệu cửa hàng (chosen by the owner at upload). */
export type DocumentCategory = "LAW" | "STORE";

export const CATEGORY_LABELS: Record<DocumentCategory, string> = {
  LAW: "Văn bản pháp luật",
  STORE: "Tài liệu cửa hàng",
};

/**
 * A cited source. DOCUMENT: a passage of a file the owner uploaded (`title` is the file name, `location` where in it;
 * `current` is false once the file was deleted). DATA: sales figures read when the question was asked (`title` names
 * them). LAW: a citation of the former built-in legal library in old conversations, never current.
 */
export type Citation = {
  kind: CitationKind;
  category: DocumentCategory | null;
  chunkId: string | null;
  documentId: string | null;
  title: string;
  location: string | null;
  current: boolean;
};

export type ChatMessage = {
  messageId: string;
  sequenceNo: number;
  role: "USER" | "ASSISTANT";
  content: string;
  citations: Citation[];
  answerStatus: AnswerStatus | null;
  createdAt: string;
};

export type ConversationDetail = {
  conversation: Conversation;
  messages: ChatMessage[];
  disclaimer: string;
};

/** A file the owner uploaded for the assistant (GET/POST /api/knowledge/documents). */
export type StoreDocument = {
  documentId: string;
  fileName: string;
  category: DocumentCategory;
  fileType: "PDF" | "DOCX" | "XLSX" | "TXT";
  sizeBytes: number;
  chunkCount: number;
  uploadedBy: string;
  createdAt: string;
};

export type AskResult = {
  conversation: Conversation;
  question: ChatMessage;
  answer: ChatMessage;
  generator: "LLM" | "TEMPLATE";
  disclaimer: string;
};
