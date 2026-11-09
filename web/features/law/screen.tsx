"use client";
import { useState, type FormEvent } from "react";
import { Button, EmptyState, Icon, Modal, PageHeading } from "@/components/ui";
import { useDemo } from "@/features/demo/provider";
type Message = { id: number; role: "user" | "assistant"; text: string };
const SAMPLE_REPLY =
  "Đây là câu trả lời mẫu để minh họa bố cục hội thoại. Nội dung pháp luật và nguồn trích dẫn đã kiểm chứng sẽ do dịch vụ tra cứu luật cung cấp khi được kết nối.";
export function LawScreen() {
  const { notify } = useDemo();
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
      <PageHeading
        title="Tra cứu luật"
        description="Hỏi đáp về thuế và quy định dành cho hộ kinh doanh."
      />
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
            <p>Chưa kết nối kho văn bản pháp luật.</p>
            <p className="muted">
              Khi tích hợp dịch vụ RAG, khu vực này sẽ hiển thị văn bản, điều
              khoản, hiệu lực và liên kết nguồn của câu trả lời.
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
