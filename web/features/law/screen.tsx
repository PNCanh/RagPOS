"use client";
import { useSearchParams } from "next/navigation";
import { useState, type FormEvent } from "react";
import { Button, EmptyState, Icon, Modal, PageHeading } from "@/components/ui";
import { LookupTab, type Selection } from "@/features/law/lookup";
import { useSession } from "@/features/session/provider";

type Tab = "lookup" | "chat";

/** SRS 2.2.5: "Tra cứu" reads the legal graph from rag-service; "Hỏi đáp" is wired to the assistant in a later branch. */
export function LawScreen() {
  const params = useSearchParams();
  const initialSelection: Selection = params.get("node")
    ? { kind: "node", id: params.get("node") as string }
    : params.get("doc")
      ? { kind: "doc", id: params.get("doc") as string }
      : null;
  const [tab, setTab] = useState<Tab>(params.get("tab") === "chat" ? "chat" : "lookup");

  return (
    <>
      <PageHeading
        title="Tra cứu luật"
        description="Văn bản, điều khoản và quy định dành cho hộ kinh doanh: thuế, đăng ký kinh doanh, hóa đơn, kế toán, lao động."
      />
      <nav className="tabs" aria-label="Chế độ tra cứu" style={{ marginBottom: 16 }}>
        <button type="button" className={tab === "lookup" ? "selected" : ""} onClick={() => setTab("lookup")}>
          Tra cứu văn bản
        </button>
        <button type="button" className={tab === "chat" ? "selected" : ""} onClick={() => setTab("chat")}>
          Hỏi đáp
        </button>
      </nav>
      {tab === "lookup" ? (
        <LookupTab initialQuery={params.get("q") ?? ""} initialSelection={initialSelection} />
      ) : (
        <ChatTab />
      )}
    </>
  );
}

type Message = { id: number; role: "user" | "assistant"; text: string };
const SAMPLE_REPLY =
  "Đây là câu trả lời mẫu để minh họa bố cục hội thoại. Trợ lý hỏi đáp có trích dẫn sẽ được nối với kho văn bản ở nhánh tiếp theo; trong lúc đó hãy dùng thẻ Tra cứu văn bản.";

function ChatTab() {
  const { notify } = useSession();
  const [messages, setMessages] = useState<Message[]>([
    { id: 1, role: "user", text: "Cách tính thuế cho hộ kinh doanh?" },
    { id: 2, role: "assistant", text: SAMPLE_REPLY },
  ]);
  const [input, setInput] = useState("");
  const [source, setSource] = useState(false);
  const [feedback, setFeedback] = useState<Record<number, string>>({});
  function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!input.trim()) return;
    setMessages((items) => [
      ...items,
      { id: (items.at(-1)?.id ?? 0) + 1, role: "user", text: input.trim() },
      {
        id: (items.at(-1)?.id ?? 0) + 2,
        role: "assistant",
        text: SAMPLE_REPLY,
      },
    ]);
    setInput("");
  }
  return (
    <>
      <section className="panel chat-panel">
        <div className="chat-header">
          <div className="row">
            <div className="product-symbol">
              <Icon name="law" size={22} />
            </div>
            <div>
              <h2>Trợ lý tra cứu luật</h2>
              <p className="subtle">
                Câu trả lời có trích dẫn nguồn khi kết nối dịch vụ
              </p>
            </div>
          </div>
          <Button variant="secondary" onClick={() => setMessages([])}>
            Cuộc trò chuyện mới
          </Button>
        </div>
        <div
          className="chat-messages"
          aria-live="polite"
          aria-label="Nội dung trò chuyện"
        >
          {!messages.length && (
            <EmptyState text="Bắt đầu cuộc trò chuyện bằng một câu hỏi." />
          )}
          {messages.map((message) => (
            <article
              className={`chat-message ${message.role}`}
              key={message.id}
            >
              {message.role === "assistant" && (
                <p className="subtle" style={{ marginBottom: 8 }}>
                  Trợ lý RagPOS
                </p>
              )}
              <p>{message.text}</p>
              {message.role === "assistant" && (
                <>
                  <button
                    className="text-link"
                    style={{ marginTop: 14 }}
                    onClick={() => setSource(true)}
                  >
                    Nguồn trích dẫn (minh họa) ↗
                  </button>
                  <div className="row" style={{ marginTop: 10 }}>
                    <button
                      className="subtle"
                      onClick={async () => {
                        try {
                          await navigator.clipboard.writeText(message.text);
                          notify("Đã sao chép câu trả lời.");
                        } catch {
                          notify(
                            "Trình duyệt chưa cho phép sao chép. Bạn có thể chọn và sao chép nội dung trực tiếp.",
                          );
                        }
                      }}
                    >
                      Sao chép
                    </button>
                    <button
                      className="subtle"
                      aria-pressed={feedback[message.id] === "helpful"}
                      onClick={() =>
                        setFeedback((values) => ({
                          ...values,
                          [message.id]: "helpful",
                        }))
                      }
                    >
                      {feedback[message.id] === "helpful" ? "✓ " : ""}Hữu ích
                    </button>
                    <button
                      className="subtle"
                      aria-pressed={feedback[message.id] === "unhelpful"}
                      onClick={() =>
                        setFeedback((values) => ({
                          ...values,
                          [message.id]: "unhelpful",
                        }))
                      }
                    >
                      {feedback[message.id] === "unhelpful" ? "✓ " : ""}Chưa hữu
                      ích
                    </button>
                  </div>
                </>
              )}
            </article>
          ))}
        </div>
        <div className="chat-compose">
          <div className="suggestions">
            {[
              "Cách tính thuế cho hộ kinh doanh?",
              "Quy định về hóa đơn điện tử?",
            ].map((text) => (
              <button key={text} onClick={() => setInput(text)}>
                {text}
              </button>
            ))}
          </div>
          <form onSubmit={send}>
            <input
              aria-label="Câu hỏi tra cứu luật"
              placeholder="Nhập câu hỏi về thuế, hóa đơn hoặc quy định kinh doanh..."
              value={input}
              onChange={(e) => setInput(e.target.value)}
              required
            />
            <Button disabled={!input.trim()} aria-label="Gửi câu hỏi">
              <Icon name="send" size={18} />
            </Button>
          </form>
          <p className="subtle">
            Nội dung trả lời là ví dụ minh họa, không thay thế tư vấn pháp lý
            chuyên môn.
          </p>
        </div>
      </section>
      {source && (
        <Modal title="Nguồn trích dẫn" onClose={() => setSource(false)}>
          <div className="stack">
            <p>Trợ lý hỏi đáp chưa được nối với kho văn bản.</p>
            <p className="muted">
              Khi tích hợp xong, khu vực này sẽ hiển thị văn bản, điều
              khoản, hiệu lực và liên kết nguồn của câu trả lời. Dùng thẻ Tra cứu văn bản để xem kho hiện có.
            </p>
            <Button variant="secondary" onClick={() => setSource(false)}>
              Đóng
            </Button>
          </div>
        </Modal>
      )}
    </>
  );
}
