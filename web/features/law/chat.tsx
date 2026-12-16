"use client";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Icon } from "@/components/ui";
import { errorMessage } from "@/lib/api";
import { lawApi } from "@/features/law/api";
import { StatusBadge } from "@/features/law/lookup";
import { useSession } from "@/features/session/provider";
import type { AnswerStatus, ChatMessage, Citation, Conversation } from "@/types/law";

const SUGGESTIONS = [
  "Hộ kinh doanh doanh thu bao nhiêu thì phải nộp thuế GTGT?",
  "Hộ kinh doanh có còn phải nộp lệ phí môn bài không?",
  "Dùng máy tính tiền thì hóa đơn điện tử lập thế nào?",
];

const STATUS_NOTES: Record<Exclude<AnswerStatus, "ANSWERED">, string> = {
  NO_EVIDENCE: "Chưa có căn cứ trong kho văn bản",
  OUT_OF_SCOPE: "Ngoài phạm vi hỗ trợ",
};

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString("vi-VN", { hour: "2-digit", minute: "2-digit", day: "2-digit", month: "2-digit" });
}

/** A clickable "Điều/Khoản – văn bản" card under an answer (SRS 2.2.5.2: open the source in the graph). */
function CitationCard({ citation, index, onOpen }: { citation: Citation; index: number; onOpen: (nodeId: string) => void }) {
  return (
    <button type="button" className={`law-citation${citation.current ? "" : " stale"}`} onClick={() => onOpen(citation.nodeId)}>
      <span className="law-citation-index">[{index}]</span>
      <span className="law-citation-body">
        <strong>
          {citation.path} · {citation.docNumber}
        </strong>
        {citation.heading && <span className="subtle">{citation.heading}</span>}
        {citation.docTitle && <span className="subtle">{citation.docTitle}</span>}
      </span>
      <span className="row" style={{ gap: 6 }}>
        {citation.effectiveStatus && <StatusBadge status={citation.effectiveStatus} />}
        {!citation.current && <Badge tone="gray">Văn bản đã thay đổi</Badge>}
      </span>
    </button>
  );
}

function AssistantMessage({
  message,
  disclaimer,
  onOpenNode,
}: {
  message: ChatMessage;
  disclaimer: string;
  onOpenNode: (nodeId: string) => void;
}) {
  const { notify } = useSession();
  const status = message.answerStatus ?? "ANSWERED";
  return (
    <article className="chat-message assistant">
      <div className="row" style={{ justifyContent: "space-between", marginBottom: 8 }}>
        <p className="subtle">Trợ lý RagPOS · {formatTime(message.createdAt)}</p>
        {status !== "ANSWERED" && <Badge tone="amber">{STATUS_NOTES[status]}</Badge>}
      </div>
      <p className="chat-text">{message.content}</p>
      {message.citations.length > 0 && (
        <div className="law-citations">
          <p className="subtle">Trích dẫn</p>
          {message.citations.map((citation, i) => (
            <CitationCard key={citation.nodeId + i} citation={citation} index={i + 1} onOpen={onOpenNode} />
          ))}
        </div>
      )}
      <div className="row" style={{ marginTop: 10, justifyContent: "space-between" }}>
        <p className="subtle">{disclaimer}</p>
        <button
          className="subtle"
          type="button"
          onClick={async () => {
            try {
              await navigator.clipboard.writeText(message.content);
              notify("Đã sao chép câu trả lời.");
            } catch {
              notify("Trình duyệt chưa cho phép sao chép. Bạn có thể chọn và sao chép nội dung trực tiếp.");
            }
          }}
        >
          Sao chép
        </button>
      </div>
    </article>
  );
}

/** SRS 2.2.5.2: natural-language questions answered from the legal graph with citations; history per user. */
export function ChatTab({ onOpenNode }: { onOpenNode: (nodeId: string) => void }) {
  const [conversations, setConversations] = useState<Conversation[] | null>(null);
  const [current, setCurrent] = useState<string | null>(null);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [disclaimer, setDisclaimer] = useState("");
  const [loadedId, setLoadedId] = useState<string | null>(null);
  const [input, setInput] = useState("");
  const [sending, setSending] = useState(false);
  const [error, setError] = useState("");
  const endRef = useRef<HTMLDivElement>(null);
  const loadingHistory = current !== null && loadedId !== current;

  useEffect(() => {
    lawApi
      .conversations()
      .then(setConversations)
      .catch((e) => setError(errorMessage(e)));
  }, []);

  useEffect(() => {
    if (!current) return;
    let cancelled = false;
    lawApi
      .conversation(current)
      .then((detail) => {
        if (cancelled) return;
        setMessages(detail.messages);
        setDisclaimer(detail.disclaimer);
      })
      .catch((e) => !cancelled && setError(errorMessage(e)))
      .finally(() => !cancelled && setLoadedId(current));
    return () => {
      cancelled = true;
    };
  }, [current]);

  useEffect(() => {
    endRef.current?.scrollIntoView({ block: "end" });
  }, [messages.length, sending]);

  function startNew() {
    setCurrent(null);
    setLoadedId(null);
    setMessages([]);
    setError("");
  }

  async function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const content = input.trim();
    if (!content || sending) return;
    setSending(true);
    setError("");
    try {
      let id = current;
      if (!id) {
        const created = await lawApi.createConversation();
        id = created.conversationId;
        setCurrent(id);
        setLoadedId(id);
      }
      const result = await lawApi.ask(id, content);
      setMessages((items) => [...items, result.question, result.answer]);
      setDisclaimer(result.disclaimer);
      setConversations((items) => [
        result.conversation,
        ...(items ?? []).filter((c) => c.conversationId !== result.conversation.conversationId),
      ]);
      setInput("");
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setSending(false);
    }
  }

  return (
    <div className="chat-layout">
      <aside className="panel chat-history">
        <div className="panel-heading">
          <h2>Lịch sử</h2>
          <Button variant="secondary" onClick={startNew} disabled={!current && !messages.length}>
            Mới
          </Button>
        </div>
        {conversations === null ? (
          <p className="muted" style={{ padding: 16 }}>
            Đang tải...
          </p>
        ) : conversations.length === 0 ? (
          <p className="muted" style={{ padding: 16 }}>
            Chưa có cuộc trò chuyện nào.
          </p>
        ) : (
          <ul className="law-list">
            {conversations.map((c) => (
              <li key={c.conversationId}>
                <button
                  type="button"
                  className={`law-hit${c.conversationId === current ? " selected" : ""}`}
                  onClick={() => setCurrent(c.conversationId)}
                >
                  <strong>{c.title ?? "Cuộc trò chuyện mới"}</strong>
                  <p className="subtle">
                    {formatTime(c.updatedAt)} · {Math.floor(c.messageCount / 2)} câu hỏi
                  </p>
                </button>
              </li>
            ))}
          </ul>
        )}
      </aside>

      <section className="panel chat-panel">
        <div className="chat-header">
          <div className="row">
            <div className="product-symbol">
              <Icon name="law" size={22} />
            </div>
            <div>
              <h2>Trợ lý tra cứu luật</h2>
              <p className="subtle">Trả lời từ kho văn bản pháp luật dành cho hộ kinh doanh, kèm trích dẫn Điều/Khoản.</p>
            </div>
          </div>
        </div>
        <div className="chat-messages" aria-live="polite" aria-label="Nội dung trò chuyện">
          {loadingHistory ? (
            <p className="muted">Đang tải cuộc trò chuyện...</p>
          ) : !messages.length ? (
            <EmptyState text="Đặt một câu hỏi về thuế, hóa đơn, đăng ký kinh doanh, kế toán hoặc lao động." />
          ) : (
            messages.map((message) =>
              message.role === "USER" ? (
                <article className="chat-message user" key={message.messageId}>
                  <p className="chat-text">{message.content}</p>
                </article>
              ) : (
                <AssistantMessage key={message.messageId} message={message} disclaimer={disclaimer} onOpenNode={onOpenNode} />
              ),
            )
          )}
          {sending && <p className="muted">Đang tra cứu kho văn bản...</p>}
          <div ref={endRef} />
        </div>
        <div className="chat-compose">
          {error && <p className="text-danger">{error}</p>}
          {!messages.length && (
            <div className="suggestions">
              {SUGGESTIONS.map((text) => (
                <button key={text} type="button" onClick={() => setInput(text)}>
                  {text}
                </button>
              ))}
            </div>
          )}
          <form onSubmit={send}>
            <input
              aria-label="Câu hỏi tra cứu luật"
              placeholder="Nhập câu hỏi về thuế, hóa đơn hoặc quy định kinh doanh..."
              value={input}
              onChange={(e) => setInput(e.target.value)}
              maxLength={2000}
              required
            />
            <Button disabled={!input.trim() || sending} aria-label="Gửi câu hỏi">
              <Icon name="send" size={18} />
            </Button>
          </form>
        </div>
      </section>
    </div>
  );
}
