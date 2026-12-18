"use client";
import { useEffect, useState, type FormEvent, type ReactNode } from "react";
import { Badge, Button, EmptyState, Icon } from "@/components/ui";
import { lawApi, type LawFilters } from "@/features/law/api";
import { errorMessage } from "@/lib/api";
import { formatDate } from "@/lib/format";
import {
  DOC_TYPE_LABELS,
  FIELD_LABELS,
  RELATION_LABELS,
  STATUS_LABELS,
  type DocumentDetail,
  type EffectiveStatus,
  type LegalDocument,
  type LegalNode,
  type LegalRelation,
  type NodeDetail,
  type NodeRef,
  type SearchResult,
} from "@/types/law";

export type Selection = { kind: "doc"; id: string } | { kind: "node"; id: string } | null;

const SUGGESTIONS = ["lệ phí môn bài", "mức doanh thu chịu thuế", "chế độ kế toán hộ kinh doanh", "hóa đơn điện tử máy tính tiền"];

function statusTone(status: EffectiveStatus): "green" | "amber" | "red" {
  return status === "CON_HIEU_LUC" ? "green" : status === "SUA_DOI_BO_SUNG" ? "amber" : "red";
}

export function StatusBadge({ status }: { status: EffectiveStatus }) {
  return <Badge tone={statusTone(status)}>{STATUS_LABELS[status]}</Badge>;
}

/** Search snippets mark matched words with [[ ]]. */
function Snippet({ text }: { text: string }) {
  const parts: ReactNode[] = [];
  const pattern = /\[\[(.+?)\]\]/g;
  let last = 0;
  let match: RegExpExecArray | null;
  while ((match = pattern.exec(text)) !== null) {
    if (match.index > last) parts.push(text.slice(last, match.index));
    parts.push(<mark key={match.index}>{match[1]}</mark>);
    last = match.index + match[0].length;
  }
  if (last < text.length) parts.push(text.slice(last));
  return <p className="law-snippet">{parts}</p>;
}

/** SRS 2.2.5.1: keyword / document-number / concept search with type, field and status filters; tree and relations. */
export function LookupTab({
  initialQuery,
  initialSelection,
}: {
  initialQuery: string;
  initialSelection: Selection;
}) {
  const [input, setInput] = useState(initialQuery);
  const [query, setQuery] = useState(initialQuery);
  const [filters, setFilters] = useState<LawFilters>({});
  const [documents, setDocuments] = useState<LegalDocument[] | null>(null);
  const [result, setResult] = useState<SearchResult | null>(null);
  const [selection, setSelection] = useState<Selection>(initialSelection);
  const [error, setError] = useState("");
  const [loadedKey, setLoadedKey] = useState("");
  const requestKey = `${query}|${filters.type ?? ""}|${filters.field ?? ""}|${filters.status ?? ""}`;
  const loading = loadedKey !== requestKey;

  useEffect(() => {
    let cancelled = false;
    const key = `${query}|${filters.type ?? ""}|${filters.field ?? ""}|${filters.status ?? ""}`;
    const request = query
      ? lawApi.search(query, filters).then((hits) => {
          if (cancelled) return;
          setResult(hits);
          setDocuments(null);
        })
      : lawApi.documents("", filters).then((docs) => {
          if (cancelled) return;
          setDocuments(docs);
          setResult(null);
        });
    request
      .then(() => {
        if (!cancelled) setError("");
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setLoadedKey(key);
      });
    return () => {
      cancelled = true;
    };
  }, [query, filters]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setQuery(input.trim());
  }

  function updateFilter(key: keyof LawFilters, value: string) {
    setFilters((current) => ({ ...current, [key]: value || undefined }));
  }

  return (
    <div className="stack">
      <section className="panel">
        <form className="panel-toolbar law-toolbar" onSubmit={submit}>
          <div className="search-input" style={{ flex: 1 }}>
            <Icon name="search" />
            <input
              aria-label="Từ khóa, số hiệu văn bản hoặc khái niệm pháp lý"
              placeholder="Từ khóa, số hiệu (40/2021/TT-BTC) hoặc khái niệm (lệ phí môn bài)…"
              value={input}
              onChange={(e) => setInput(e.target.value)}
            />
          </div>
          <select aria-label="Loại văn bản" value={filters.type ?? ""} onChange={(e) => updateFilter("type", e.target.value)}>
            <option value="">Mọi loại văn bản</option>
            {Object.entries(DOC_TYPE_LABELS).map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
          <select aria-label="Lĩnh vực" value={filters.field ?? ""} onChange={(e) => updateFilter("field", e.target.value)}>
            <option value="">Mọi lĩnh vực</option>
            {Object.entries(FIELD_LABELS).map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
          <select aria-label="Hiệu lực" value={filters.status ?? ""} onChange={(e) => updateFilter("status", e.target.value)}>
            <option value="">Mọi trạng thái</option>
            {Object.entries(STATUS_LABELS).map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
          <Button type="submit">Tra cứu</Button>
          {query && (
            <Button
              type="button"
              variant="secondary"
              onClick={() => {
                setInput("");
                setQuery("");
              }}
            >
              Xóa
            </Button>
          )}
        </form>
        {!query && (
          <div className="suggestions" style={{ padding: "12px 24px" }}>
            {SUGGESTIONS.map((text) => (
              <button
                key={text}
                type="button"
                onClick={() => {
                  setInput(text);
                  setQuery(text);
                }}
              >
                {text}
              </button>
            ))}
          </div>
        )}
      </section>

      {error && <p className="text-danger">{error}</p>}

      <div className="law-layout">
        <section className="panel">
          <div className="panel-heading">
            <div>
              <h2>{query ? "Kết quả tra cứu" : "Văn bản pháp luật"}</h2>
              <p className="subtle">
                {loading
                  ? "Đang tải…"
                  : query
                    ? result
                      ? `${result.total} điều khoản phù hợp${result.semantic ? " (toàn văn + ngữ nghĩa)" : " (tìm toàn văn)"}`
                      : ""
                    : `${documents?.length ?? 0} văn bản trong kho`}
              </p>
            </div>
          </div>
          {query ? (
            <HitList result={result} onSelect={(id) => setSelection({ kind: "node", id })} selected={selection} />
          ) : (
            <DocumentList documents={documents} onSelect={(id) => setSelection({ kind: "doc", id })} selected={selection} />
          )}
        </section>
        <section className="panel law-detail">
          {selection === null && (
            <EmptyState text="Chọn một văn bản hoặc điều khoản để xem nội dung, cấu trúc và văn bản liên quan." />
          )}
          {selection?.kind === "doc" && <DocumentView documentId={selection.id} onSelect={setSelection} />}
          {selection?.kind === "node" && <NodeView nodeId={selection.id} onSelect={setSelection} />}
        </section>
      </div>
    </div>
  );
}

function HitList({
  result,
  onSelect,
  selected,
}: {
  result: SearchResult | null;
  onSelect: (nodeId: string) => void;
  selected: Selection;
}) {
  if (!result) return <div className="panel-body muted">Đang tìm…</div>;
  if (!result.hits.length) {
    return <EmptyState text="Chưa có điều khoản nào trong kho khớp với từ khóa. Thử từ khác hoặc bỏ bộ lọc." />;
  }
  return (
    <ul className="law-list">
      {result.hits.map((hit) => (
        <li key={hit.node.nodeId}>
          <button
            type="button"
            className={`law-hit ${selected?.kind === "node" && selected.id === hit.node.nodeId ? "selected" : ""}`}
            onClick={() => onSelect(hit.node.nodeId)}
          >
            <div className="row" style={{ justifyContent: "space-between", gap: 8 }}>
              <strong>
                {hit.node.path}
                {hit.node.heading ? ` · ${hit.node.heading}` : ""}
              </strong>
              <StatusBadge status={hit.node.effectiveStatus} />
            </div>
            <p className="subtle">
              {DOC_TYPE_LABELS[hit.node.docType]} {hit.node.docNumber} · {hit.node.docTitle}
            </p>
            <Snippet text={hit.snippet} />
          </button>
        </li>
      ))}
    </ul>
  );
}

function DocumentList({
  documents,
  onSelect,
  selected,
}: {
  documents: LegalDocument[] | null;
  onSelect: (documentId: string) => void;
  selected: Selection;
}) {
  if (!documents) return <div className="panel-body muted">Đang tải…</div>;
  if (!documents.length) return <EmptyState text="Không có văn bản nào khớp bộ lọc." />;
  return (
    <ul className="law-list">
      {documents.map((doc) => (
        <li key={doc.documentId}>
          <button
            type="button"
            className={`law-hit ${selected?.kind === "doc" && selected.id === doc.documentId ? "selected" : ""}`}
            onClick={() => onSelect(doc.documentId)}
          >
            <div className="row" style={{ justifyContent: "space-between", gap: 8 }}>
              <strong>
                {DOC_TYPE_LABELS[doc.docType]} {doc.docNumber}
              </strong>
              <StatusBadge status={doc.effectiveStatus} />
            </div>
            <p>{doc.title}</p>
            <p className="subtle">
              {FIELD_LABELS[doc.field]} · {doc.issuer} · ban hành {formatDate(doc.issuedDate)} · {doc.articleCount} điều
            </p>
          </button>
        </li>
      ))}
    </ul>
  );
}

function DocumentHeader({ document }: { document: LegalDocument }) {
  return (
    <div className="stack" style={{ gap: 6 }}>
      <div className="row" style={{ gap: 8, flexWrap: "wrap" }}>
        <Badge tone="gray">{DOC_TYPE_LABELS[document.docType]}</Badge>
        <Badge tone="blue">{FIELD_LABELS[document.field]}</Badge>
        <StatusBadge status={document.effectiveStatus} />
      </div>
      <h2>
        {document.docNumber} · {document.title}
      </h2>
      <p className="subtle">
        {document.issuer} · ban hành {formatDate(document.issuedDate)}
        {document.effectiveDate ? ` · hiệu lực ${formatDate(document.effectiveDate)}` : ""} · phiên bản dữ liệu{" "}
        {document.sourceVersion}
      </p>
      {document.summary && <p className="muted">{document.summary}</p>}
      {document.sourceUrl && (
        <a className="text-link" href={document.sourceUrl} target="_blank" rel="noreferrer">
          Nguồn văn bản gốc ↗
        </a>
      )}
    </div>
  );
}

function RelationList({
  relations,
  anchorDocumentId,
  anchorNodeId,
  onSelect,
}: {
  relations: LegalRelation[];
  anchorDocumentId?: string;
  anchorNodeId?: string;
  onSelect: (selection: Selection) => void;
}) {
  if (!relations.length) return <p className="muted">Chưa ghi nhận văn bản hướng dẫn, sửa đổi hay thay thế.</p>;
  function other(relation: LegalRelation): { ref: NodeRef; outgoing: boolean } {
    const outgoing = anchorNodeId ? relation.from.nodeId === anchorNodeId : relation.from.documentId === anchorDocumentId;
    return { ref: outgoing ? relation.to : relation.from, outgoing };
  }
  return (
    <ul className="law-relations">
      {relations.map((relation) => {
        const { ref, outgoing } = other(relation);
        const self = outgoing ? relation.from : relation.to;
        return (
          <li key={relation.relationId}>
            <span className="subtle">
              {self.label}
              {outgoing ? ` ${RELATION_LABELS[relation.relationType]} ` : ` được ${RELATION_LABELS[relation.relationType]} bởi `}
            </span>
            <button type="button" className="text-link" onClick={() => onSelect({ kind: "node", id: ref.nodeId })}>
              {ref.path} · {ref.docNumber}
            </button>{" "}
            <StatusBadge status={ref.effectiveStatus} />
            {relation.note && <span className="subtle"> — {relation.note}</span>}
          </li>
        );
      })}
    </ul>
  );
}

function DocumentView({ documentId, onSelect }: { documentId: string; onSelect: (selection: Selection) => void }) {
  const [detail, setDetail] = useState<DocumentDetail | null>(null);
  const [error, setError] = useState("");

  useEffect(() => {
    let cancelled = false;
    lawApi
      .document(documentId)
      .then((data) => {
        if (!cancelled) {
          setDetail(data);
          setError("");
        }
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [documentId]);

  if (error) return <div className="panel-body text-danger">{error}</div>;
  if (!detail || detail.document.documentId !== documentId) return <div className="panel-body muted">Đang tải văn bản…</div>;

  const chapters = detail.nodes.filter((n) => n.level === "CHUONG");
  const articles = detail.nodes.filter((n) => n.level === "DIEU");
  const byChapter = new Map<string | null, LegalNode[]>();
  for (const article of articles) {
    const list = byChapter.get(article.parentId) ?? [];
    list.push(article);
    byChapter.set(article.parentId, list);
  }
  const groups: { chapter: LegalNode | null; articles: LegalNode[] }[] = [
    ...chapters.map((chapter) => ({ chapter, articles: byChapter.get(chapter.nodeId) ?? [] })),
  ];
  if (byChapter.has(null)) groups.unshift({ chapter: null, articles: byChapter.get(null) ?? [] });

  return (
    <div className="panel-body stack" style={{ gap: 20 }}>
      <DocumentHeader document={detail.document} />
      <div>
        <h3>Cấu trúc văn bản</h3>
        <p className="subtle">Chọn một điều để xem toàn văn và các khoản.</p>
        <div className="law-tree">
          {groups.map((group) => (
            <div key={group.chapter?.nodeId ?? "root"}>
              {group.chapter && (
                <p className="law-chapter">
                  {group.chapter.label}
                  {group.chapter.heading ? ` · ${group.chapter.heading}` : ""}
                </p>
              )}
              <ul>
                {group.articles.map((article) => (
                  <li key={article.nodeId}>
                    <button type="button" className="text-link" onClick={() => onSelect({ kind: "node", id: article.nodeId })}>
                      {article.label}
                      {article.heading ? `. ${article.heading}` : ""}
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </div>
      </div>
      <div>
        <h3>Văn bản liên quan</h3>
        <RelationList relations={detail.relations} anchorDocumentId={documentId} onSelect={onSelect} />
      </div>
    </div>
  );
}

function NodeView({ nodeId, onSelect }: { nodeId: string; onSelect: (selection: Selection) => void }) {
  const [detail, setDetail] = useState<NodeDetail | null>(null);
  const [error, setError] = useState("");

  useEffect(() => {
    let cancelled = false;
    lawApi
      .node(nodeId)
      .then((data) => {
        if (!cancelled) {
          setDetail(data);
          setError("");
        }
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [nodeId]);

  if (error) return <div className="panel-body text-danger">{error}</div>;
  if (!detail || detail.node.nodeId !== nodeId) return <div className="panel-body muted">Đang tải điều khoản…</div>;

  const { node, document, ancestors, children, relations } = detail;
  return (
    <div className="panel-body stack" style={{ gap: 20 }}>
      <div className="stack" style={{ gap: 6 }}>
        <div className="row" style={{ gap: 8, flexWrap: "wrap" }}>
          <button type="button" className="text-link" onClick={() => onSelect({ kind: "doc", id: document.documentId })}>
            {DOC_TYPE_LABELS[document.docType]} {document.docNumber}
          </button>
          <StatusBadge status={document.effectiveStatus} />
          <span className="subtle">phiên bản dữ liệu {document.sourceVersion}</span>
        </div>
        <p className="law-breadcrumb">
          {ancestors.map((ancestor) => (
            <span key={ancestor.nodeId}>
              <button type="button" className="text-link" onClick={() => onSelect({ kind: "node", id: ancestor.nodeId })}>
                {ancestor.label}
              </button>
              {" › "}
            </span>
          ))}
          <strong>{node.label}</strong>
        </p>
        <h2>
          {node.label}
          {node.heading ? `. ${node.heading}` : ""}
        </h2>
        <p className="subtle">{document.title}</p>
      </div>
      {/* An article's text is its clauses, so with children present only the clauses are shown. */}
      {node.content && children.length === 0 && <p className="law-content">{node.content}</p>}
      {children.length > 0 && (
        <div>
          <h3>Nội dung chi tiết</h3>
          <ul className="law-children">
            {children.map((child) => (
              <li key={child.nodeId}>
                <button type="button" className="text-link" onClick={() => onSelect({ kind: "node", id: child.nodeId })}>
                  {child.label}
                  {child.heading ? `. ${child.heading}` : ""}
                </button>
                {child.content && <p className="law-content">{child.content}</p>}
              </li>
            ))}
          </ul>
        </div>
      )}
      <div>
        <h3>Văn bản liên quan</h3>
        <RelationList relations={relations} anchorNodeId={nodeId} onSelect={onSelect} />
      </div>
      {document.sourceUrl && (
        <a className="text-link" href={document.sourceUrl} target="_blank" rel="noreferrer">
          Nguồn văn bản gốc ↗
        </a>
      )}
    </div>
  );
}
