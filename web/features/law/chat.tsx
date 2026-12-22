"use client";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Icon } from "@/components/ui";
import { errorMessage } from "@/lib/api";
import { lawApi } from "@/features/law/api";
import { useSession } from "@/features/session/provider";
import { CATEGORY_LABELS, type AnswerStatus, type ChatMessage, type Citation, type Conversation } from "@/types/law";

const SUGGESTIONS = [
  "Doanh thu tuần này là bao nhiêu?",
  "Những mặt hàng nào sắp hết hàng?",
  "Cửa hàng có bao nhiêu tài khoản nhân viên?",
  "Sự kiện sắp tới của cửa hàng là gì?",
];

const STATUS_NOTES: Record<Exclude<AnswerStatus, "ANSWERED">, string> = {
  NO_EVIDENCE: "Chưa có dữ liệu hoặc căn cứ phù hợp",
  OUT_OF_SCOPE: "Ngoài phạm vi hỗ trợ",
};

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString("vi-VN", { hour: "2-digit", minute: "2-digit", day: "2-digit", month: "2-digit" });
}

function citationLabel(citation: Citation): string {
  if (citation.kind === "DATA") return citation.title;
  return citation.location ? `${citation.title} (${citation.location})` : citation.title;
}

/** One short line naming where the answer came from; a deleted file is struck through. */
function Sources({ citations }: { citations: Citation[] }) {
  return (
    <p className="chat-sources subtle">
      Nguồn:{" "}
      {citations.map((citation, i) => (
        <span key={(citation.chunkId ?? citation.title) + i}>
          {i > 0 && " · "}
          <span
            className={citation.current ? undefined : "stale"}
            title={citation.kind === "DATA" ? "Dữ liệu bán hàng tại thời điểm trả lời" : citation.category ? CATEGORY_LABELS[citation.category] : undefined}
          >
            {citationLabel(citation)}
          </span>
          {!citation.current && " (không còn)"}
        </span>
      ))}
    </p>
  );
}

function AssistantMessage({ message, disclaimer }: { message: ChatMessage; disclaimer: string }) {
  const { notify } = useSession();
  const status = message.answerStatus ?? "ANSWERED";
  return (
    <article className="chat-message assistant">
      <div className="row" style={{ justifyContent: "space-between", marginBottom: 8 }}>
        <p className="subtle">Trợ lý RagPOS · {formatTime(message.createdAt)}</p>
        {status !== "ANSWERED" && <Badge tone="amber">{STATUS_NOTES[status]}</Badge>}
      </div>
      <p className="chat-text">{message.content}</p>
      {message.citations.length > 0 && <Sources citations={message.citations} />}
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

/** SRS 2.2.5.2: questions answered from sales data and the uploaded documents with citations; history per user. */
export function ChatTab() {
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
              <h2>Trợ lý RagPOS</h2>
              <p className="subtle">
                Trả lời từ số liệu bán hàng và các tài liệu chủ hộ tải lên (văn bản pháp luật, tài liệu cửa hàng), kèm nguồn trích dẫn.
              </p>
            </div>
          </div>
        </div>
        <div className="chat-messages" aria-live="polite" aria-label="Nội dung trò chuyện">
          {loadingHistory ? (
            <p className="muted">Đang tải cuộc trò chuyện...</p>
          ) : !messages.length ? (
            <EmptyState text="Hỏi về doanh thu, đơn hàng, sản phẩm, tồn kho, nhân viên và quyền, sự kiện của cửa hàng hoặc các văn bản pháp luật đã tải lên." />
          ) : (
            messages.map((message) =>
              message.role === "USER" ? (
                <article className="chat-message user" key={message.messageId}>
                  <p className="chat-text">{message.content}</p>
                </article>
              ) : (
                <AssistantMessage key={message.messageId} message={message} disclaimer={disclaimer} />
              ),
            )
          )}
          {sending && <p className="muted">Đang tra cứu dữ liệu...</p>}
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
              aria-label="Câu hỏi cho trợ lý"
              placeholder="Ví dụ: Doanh thu ngày 20/12/2026? Sản phẩm nào giá dưới 20k? Quyền của Lê Lan là gì?"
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
