"use client";
import { useSearchParams } from "next/navigation";
import { useState } from "react";
import { PageHeading } from "@/components/ui";
import { ChatTab } from "@/features/law/chat";
import { StoreDocumentsTab } from "@/features/law/store-documents";
import { useSession } from "@/features/session/provider";

type Tab = "chat" | "documents";

/**
 * SRS 2.2.5: "Hỏi đáp" asks the assistant (sales data and the files the owner uploaded); "Tài liệu" (knowledge.manage)
 * holds those files, legal documents and store documents alike.
 */
export function LawScreen() {
  const params = useSearchParams();
  const { hasPermission } = useSession();
  const canManageDocuments = hasPermission("knowledge.manage");
  const [tab, setTab] = useState<Tab>(params.get("tab") === "documents" && canManageDocuments ? "documents" : "chat");

  return (
    <>
      <PageHeading
        title="Trợ lý RagPOS"
        description="Hỏi đáp về doanh thu, đơn hàng, tồn kho và các tài liệu chủ hộ tải lên: văn bản pháp luật, sự kiện, khuyến mãi, nội quy của cửa hàng."
      />
      {canManageDocuments && (
        <nav className="tabs" aria-label="Chế độ trợ lý" style={{ marginBottom: 16 }}>
          <button type="button" className={tab === "chat" ? "selected" : ""} onClick={() => setTab("chat")}>
            Hỏi đáp
          </button>
          <button type="button" className={tab === "documents" ? "selected" : ""} onClick={() => setTab("documents")}>
            Tài liệu
          </button>
        </nav>
      )}
      {tab === "documents" ? <StoreDocumentsTab /> : <ChatTab />}
    </>
  );
}
