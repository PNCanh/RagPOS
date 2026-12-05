"use client";
import { useSearchParams } from "next/navigation";
import { useState } from "react";
import { PageHeading } from "@/components/ui";
import { ChatTab } from "@/features/law/chat";
import { LookupTab, type Selection } from "@/features/law/lookup";

type Tab = "lookup" | "chat";

/** SRS 2.2.5: "Tra cứu" browses the legal graph; "Hỏi đáp" asks the assistant, whose citations open in "Tra cứu". */
export function LawScreen() {
  const params = useSearchParams();
  const fromUrl: Selection = params.get("node")
    ? { kind: "node", id: params.get("node") as string }
    : params.get("doc")
      ? { kind: "doc", id: params.get("doc") as string }
      : null;
  const [tab, setTab] = useState<Tab>(params.get("tab") === "chat" ? "chat" : "lookup");
  // Remounting LookupTab with a new key is how a citation card hands its node over.
  const [lookup, setLookup] = useState<{ key: number; selection: Selection }>({ key: 0, selection: fromUrl });
  function openNode(nodeId: string) {
    setLookup((l) => ({ key: l.key + 1, selection: { kind: "node", id: nodeId } }));
    setTab("lookup");
  }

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
        <LookupTab key={lookup.key} initialQuery={lookup.key ? "" : params.get("q") ?? ""} initialSelection={lookup.selection} />
      ) : (
        <ChatTab onOpenNode={openNode} />
      )}
    </>
  );
}
