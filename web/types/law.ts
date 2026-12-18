/** Shapes returned by rag-service (`/api/law/*`). */
export type DocType = "LUAT" | "NGHI_QUYET" | "NGHI_DINH" | "THONG_TU";
export type LegalField = "THUE" | "DANG_KY_KD" | "HOA_DON" | "KE_TOAN" | "LAO_DONG" | "KHAC";
export type EffectiveStatus = "CON_HIEU_LUC" | "SUA_DOI_BO_SUNG" | "HET_HIEU_LUC";
export type NodeLevel = "CHUONG" | "DIEU" | "KHOAN" | "DIEM";
export type RelationType = "GUIDES" | "AMENDS" | "REPLACES" | "REFERS";

export const DOC_TYPE_LABELS: Record<DocType, string> = {
  LUAT: "Luật",
  NGHI_QUYET: "Nghị quyết",
  NGHI_DINH: "Nghị định",
  THONG_TU: "Thông tư",
};

export const FIELD_LABELS: Record<LegalField, string> = {
  THUE: "Thuế",
  DANG_KY_KD: "Đăng ký kinh doanh",
  HOA_DON: "Hóa đơn",
  KE_TOAN: "Kế toán",
  LAO_DONG: "Lao động",
  KHAC: "Khác",
};

export const STATUS_LABELS: Record<EffectiveStatus, string> = {
  CON_HIEU_LUC: "Còn hiệu lực",
  SUA_DOI_BO_SUNG: "Đã sửa đổi, bổ sung",
  HET_HIEU_LUC: "Hết hiệu lực",
};

export const RELATION_LABELS: Record<RelationType, string> = {
  GUIDES: "hướng dẫn",
  AMENDS: "sửa đổi, bổ sung",
  REPLACES: "thay thế",
  REFERS: "dẫn chiếu",
};

export type LegalDocument = {
  documentId: string;
  docNumber: string;
  title: string;
  docType: DocType;
  field: LegalField;
  issuer: string;
  issuedDate: string;
  effectiveDate: string | null;
  effectiveStatus: EffectiveStatus;
  sourceUrl: string | null;
  summary: string | null;
  sourceVersion: number;
  articleCount: number;
};

export type LegalNode = {
  nodeId: string;
  documentId: string;
  parentId: string | null;
  nodeKey: string;
  level: NodeLevel;
  label: string;
  heading: string | null;
  content: string | null;
  path: string;
  position: number;
};

export type NodeRef = {
  nodeId: string;
  documentId: string;
  docNumber: string;
  docTitle: string;
  docType: DocType;
  field: LegalField;
  effectiveStatus: EffectiveStatus;
  sourceVersion: number;
  level: NodeLevel;
  label: string;
  heading: string | null;
  path: string;
};

export type LegalRelation = {
  relationId: string;
  relationType: RelationType;
  note: string | null;
  from: NodeRef;
  to: NodeRef;
};

export type DocumentDetail = {
  document: LegalDocument;
  nodes: LegalNode[];
  relations: LegalRelation[];
};

export type NodeDetail = {
  node: LegalNode;
  document: LegalDocument;
  ancestors: LegalNode[];
  children: LegalNode[];
  relations: LegalRelation[];
};

export type SearchHit = {
  node: NodeRef;
  /** Matched words are wrapped in [[ ]]. */
  snippet: string;
  score: number;
  matchedBy: "FULL_TEXT" | "SEMANTIC" | "BOTH" | "DOC_NUMBER";
};

export type SearchResult = {
  query: string;
  semantic: boolean;
  total: number;
  hits: SearchHit[];
};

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

/** A cited article/clause; `current` is false when the node was re-ingested or removed since the answer. */
export type Citation = {
  nodeId: string;
  documentId: string;
  docNumber: string;
  docTitle: string | null;
  effectiveStatus: EffectiveStatus | null;
  level: NodeLevel | null;
  label: string;
  heading: string | null;
  path: string;
  sourceVersion: number;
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

export type AskResult = {
  conversation: Conversation;
  question: ChatMessage;
  answer: ChatMessage;
  generator: "LLM" | "TEMPLATE";
  disclaimer: string;
};
