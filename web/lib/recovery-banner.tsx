"use client";
import { Button } from "@/components/ui";
import type { SubmissionState } from "@/lib/submission-guard";

export function RecoveryBanner({
  state,
  formError,
  storageWarning,
  refreshError,
  busy,
  onCheckStatus,
  onRetryUnchanged,
  onVerifyReentered,
  onRetryRefresh,
}: {
  state: SubmissionState;
  formError?: string;
  storageWarning?: string | null;
  refreshError?: string | null;
  busy?: boolean;
  onCheckStatus?: () => void;
  onRetryUnchanged?: () => void;
  onVerifyReentered?: () => void;
  onRetryRefresh?: () => void;
}) {
  const showStateBanner =
    state.status === "UNCERTAIN_LOCKED" ||
    state.status === "CONFLICT_LOCKED" ||
    state.status === "RECOVERY_PAYLOAD_MISSING" ||
    state.status === "CORRUPTED_RECOVERY_LOCKED" ||
    state.status === "SESSION_EXPIRED_UNCERTAIN" ||
    state.status === "PERMISSION_REVOKED_UNCERTAIN";

  const isSevereBanner =
    state.status === "CONFLICT_LOCKED" || state.status === "CORRUPTED_RECOVERY_LOCKED";

  return (
    <>
      {refreshError && (
        <div
          role="alert"
          className="row between wrap"
          style={{
            background: "#eff6ff",
            border: "1px solid #93c5fd",
            padding: 10,
            borderRadius: 8,
            gap: 8,
          }}
        >
          <span style={{ fontSize: 13 }}>
            <strong>Thao tác đã hoàn tất trên máy chủ</strong> nhưng chưa tải lại được dữ liệu mới nhất: {refreshError}
          </span>
          {onRetryRefresh && (
            <Button type="button" variant="secondary" disabled={busy} onClick={onRetryRefresh}>
              Tải lại danh sách
            </Button>
          )}
        </div>
      )}

      {storageWarning && state.status !== "CORRUPTED_RECOVERY_LOCKED" && (
        <div
          role="alert"
          className="row between wrap"
          style={{
            background: "#fffbeb",
            border: "1px solid #f59e0b",
            padding: 10,
            borderRadius: 8,
            gap: 8,
          }}
        >
          <span style={{ fontSize: 13 }}>{storageWarning}</span>
        </div>
      )}

      {showStateBanner ? (
        <div
          role="alert"
          className="stack"
          style={{
            background: isSevereBanner ? "#fef2f2" : "#fffbeb",
            border: `1px solid ${isSevereBanner ? "#ef4444" : "#f59e0b"}`,
            padding: 12,
            borderRadius: 8,
            gap: 8,
          }}
        >
          <div style={{ fontSize: 13 }}>
            <strong>
              {state.status === "CONFLICT_LOCKED"
                ? "Khóa trùng lặp (CONFLICT_LOCKED)"
                : state.status === "CORRUPTED_RECOVERY_LOCKED"
                  ? "Khóa an toàn do lỗi dữ liệu khôi phục (CORRUPTED_RECOVERY_LOCKED)"
                  : state.status === "RECOVERY_PAYLOAD_MISSING"
                    ? "Thiếu dữ liệu thao tác gốc"
                    : state.status === "SESSION_EXPIRED_UNCERTAIN"
                      ? "Hết phiên khi thao tác chưa rõ kết quả"
                      : state.status === "PERMISSION_REVOKED_UNCERTAIN"
                        ? "Thay đổi quyền khi thao tác chưa rõ kết quả"
                        : "Thao tác chưa xác định kết quả (đã khóa chống gửi trùng)"}
            </strong>
            {state.summaryLabel && <div className="subtle">Lệnh: {state.summaryLabel}</div>}
            <div>{state.errorMessage || formError}</div>
            {state.status === "CORRUPTED_RECOVERY_LOCKED" && (
              <div className="subtle" style={{ marginTop: 4 }}>
                Vui lòng mở danh sách sản phẩm hoặc sổ biến động kho để đối chiếu trước khi thao tác tiếp.
              </div>
            )}
          </div>
          <div className="row wrap" style={{ gap: 8 }}>
            {onCheckStatus && state.requestKey && (
              <Button
                type="button"
                variant="secondary"
                disabled={busy}
                onClick={onCheckStatus}
              >
                {busy ? "Đang kiểm tra..." : "Kiểm tra kết quả"}
              </Button>
            )}
            {state.status === "UNCERTAIN_LOCKED" && onRetryUnchanged && (
              <Button type="button" disabled={busy} onClick={onRetryUnchanged}>
                {busy ? "Đang gửi lại..." : "Thử lại đúng lệnh cũ"}
              </Button>
            )}
            {state.status === "RECOVERY_PAYLOAD_MISSING" && onVerifyReentered && (
              <Button type="button" variant="secondary" disabled={busy} onClick={onVerifyReentered}>
                Đối chiếu dữ liệu đã nhập
              </Button>
            )}
          </div>
        </div>
      ) : (
        (formError || state.errorMessage) && (
          <div
            role="alert"
            style={{ background: "#fef2f2", border: "1px solid #fecaca", padding: 12, borderRadius: 8 }}
          >
            <span className="form-error" style={{ margin: 0 }}>
              {formError || state.errorMessage}
            </span>
          </div>
        )
      )}
    </>
  );
}
