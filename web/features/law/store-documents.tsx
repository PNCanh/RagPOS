"use client";
import { useEffect, useRef, useState, type ChangeEvent } from "react";
import { Button, ConfirmDialog, EmptyState, Icon, Table } from "@/components/ui";
import { errorMessage } from "@/lib/api";
import { lawApi } from "@/features/law/api";
import { useSession } from "@/features/session/provider";
import { CATEGORY_LABELS, type DocumentCategory, type StoreDocument } from "@/types/law";

const MAX_BYTES = 10 * 1024 * 1024;
const ACCEPT = ".pdf,.docx,.xlsx,.txt,.md,.csv";
const CATEGORIES: DocumentCategory[] = ["STORE", "LAW"];
const TYPE_LABELS: Record<StoreDocument["fileType"], string> = { PDF: "PDF", DOCX: "Word", XLSX: "Excel", TXT: "Văn bản" };

function formatSize(bytes: number): string {
  return bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;
}

/**
 * Files the owner uploads so the assistant can answer from them: legal documents (everyone in the household can ask about
 * them) and store documents such as events, promotions, rules, suppliers (only users who manage documents).
 */
export function StoreDocumentsTab() {
  const { notify } = useSession();
  const [documents, setDocuments] = useState<StoreDocument[] | null>(null);
  const [category, setCategory] = useState<DocumentCategory>("STORE");
  const [uploading, setUploading] = useState(false);
  const [deleting, setDeleting] = useState<StoreDocument | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const input = useRef<HTMLInputElement>(null);
  const shown = (documents ?? []).filter((d) => d.category === category);

  useEffect(() => {
    lawApi
      .storeDocuments()
      .then(setDocuments)
      .catch((e) => setError(errorMessage(e)));
  }, []);

  async function upload(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    if (file.size > MAX_BYTES) {
      setError("Tệp tối đa 10 MB.");
      return;
    }
    setUploading(true);
    setError("");
    try {
      const created = await lawApi.uploadStoreDocument(file, category);
      setDocuments((items) => [created, ...(items ?? [])]);
      notify(`Đã thêm "${created.fileName}" (${CATEGORY_LABELS[created.category]}) vào tài liệu của trợ lý.`);
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setUploading(false);
    }
  }

  async function remove(document: StoreDocument) {
    setBusy(true);
    try {
      await lawApi.deleteStoreDocument(document.documentId);
      setDocuments((items) => (items ?? []).filter((d) => d.documentId !== document.documentId));
      notify(`Đã xóa "${document.fileName}".`);
      setDeleting(null);
    } catch (e) {
      setError(errorMessage(e));
      setDeleting(null);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="panel">
      <div className="panel-heading">
        <div>
          <h2>Tài liệu của trợ lý</h2>
          <p className="subtle">
            Trợ lý chỉ trả lời từ số liệu bán hàng và các tệp này. Văn bản pháp luật (luật, nghị định, thông tư...) dùng cho
            mọi nhân viên; tài liệu cửa hàng (sự kiện, khuyến mãi, nội quy, nhà cung cấp...) chỉ người quản lý tài liệu hỏi
            được. Hỗ trợ PDF có chữ, Word (.docx), Excel (.xlsx), TXT, MD, CSV; tối đa 10 MB mỗi tệp.
          </p>
        </div>
        <Button onClick={() => input.current?.click()} disabled={uploading}>
          <Icon name="plus" size={16} /> {uploading ? "Đang xử lý..." : `Tải lên ${CATEGORY_LABELS[category].toLowerCase()}`}
        </Button>
        <input ref={input} type="file" accept={ACCEPT} hidden onChange={upload} aria-label="Chọn tệp tài liệu" />
      </div>
      <div className="panel-toolbar">
        <div className="segmented" role="group" aria-label="Loại tài liệu">
          {CATEGORIES.map((c) => (
            <button key={c} type="button" className={category === c ? "selected" : ""} aria-pressed={category === c} onClick={() => setCategory(c)}>
              {CATEGORY_LABELS[c]}
              {documents && ` (${documents.filter((d) => d.category === c).length})`}
            </button>
          ))}
        </div>
      </div>
      {error && (
        <p className="text-danger" style={{ padding: "0 16px" }}>
          {error}
        </p>
      )}
      {documents === null ? (
        <p className="muted" style={{ padding: 16 }}>
          Đang tải...
        </p>
      ) : shown.length === 0 ? (
        <EmptyState
          text={
            category === "LAW"
              ? "Chưa có văn bản pháp luật nào. Tải lên luật, nghị định, thông tư để trợ lý trả lời câu hỏi pháp luật."
              : "Chưa có tài liệu cửa hàng nào. Tải lên lịch sự kiện, khuyến mãi, nội quy... để trợ lý trả lời về cửa hàng."
          }
        />
      ) : (
        <Table>
          <thead>
            <tr>
              <th>Tên tệp</th>
              <th>Định dạng</th>
              <th>Dung lượng</th>
              <th>Số đoạn</th>
              <th>Ngày tải lên</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {shown.map((d) => (
              <tr key={d.documentId}>
                <td>{d.fileName}</td>
                <td>{TYPE_LABELS[d.fileType]}</td>
                <td>{formatSize(d.sizeBytes)}</td>
                <td>{d.chunkCount}</td>
                <td>{new Date(d.createdAt).toLocaleString("vi-VN")}</td>
                <td>
                  <Button variant="ghost" onClick={() => setDeleting(d)} aria-label={`Xóa ${d.fileName}`}>
                    <Icon name="trash" size={16} />
                  </Button>
                </td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}
      {deleting && (
        <ConfirmDialog
          title="Xóa tài liệu"
          message={`Xóa "${deleting.fileName}"? Trợ lý sẽ không dùng tệp này để trả lời nữa.`}
          confirmLabel="Xóa"
          danger
          busy={busy}
          onConfirm={() => remove(deleting)}
          onCancel={() => setDeleting(null)}
        />
      )}
    </section>
  );
}
