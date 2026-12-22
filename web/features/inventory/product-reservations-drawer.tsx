"use client";
import { unitLabel } from "@/features/products/validation";
import { useCallback, useEffect, useRef, useState } from "react";
import { Badge, Button, EmptyState, Modal } from "@/components/ui";
import { ApiError } from "@/lib/api-client";
import { getProductReservations } from "@/features/inventory/reservation-api";
import type {
  InventoryBalanceView,
  ProductReservationsView,
} from "@/types/product-inventory";

/**
 * Displays active stock holds (R breakdown) consistently with inventory_balances.reserved_quantity (R18).
 * Intentionally omits customer/phone/amount/payment details and exposes NO manual release button.
 */
export function ProductReservationsDrawer({
  product,
  onClose,
}: {
  product: InventoryBalanceView;
  onClose: () => void;
}) {
  const [data, setData] = useState<ProductReservationsView | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const reqSeqRef = useRef(0);

  const load = useCallback(async () => {
    const seq = ++reqSeqRef.current;
    setLoading(true);
    setError("");
    try {
      const res = await getProductReservations(product.productId);
      if (seq !== reqSeqRef.current) return;
      setData(res);
    } catch (err) {
      if (seq !== reqSeqRef.current) return;
      setError(
        err instanceof ApiError
          ? err.message
          : "Không tải được chi tiết đang giữ (R). Vui lòng thử lại.",
      );
    } finally {
      if (seq === reqSeqRef.current) {
        setLoading(false);
      }
    }
  }, [product.productId]);

  useEffect(() => {
    void Promise.resolve().then(() => load());
  }, [load]);

  return (
    <Modal
      title={`Chi tiết hàng đang giữ (R) · ${product.sku} · ${product.productName}`}
      onClose={onClose}
      wide
    >
      <div className="stack">
        <div
          className="row between wrap"
          style={{
            background: "#f8fafc",
            border: "1px solid #e2e8f0",
            padding: 12,
            borderRadius: 8,
            gap: 10,
          }}
        >
          <div>
            <strong>
              Tổng đang giữ (R):{" "}
              {data ? data.reservedTotal : (product.reservedQuantity ?? 0)} {unitLabel(product.unitCode)}
            </strong>
            {data && (
              <div className="subtle" style={{ marginTop: 4 }}>
                Chụp nhất quán lúc: {new Date(data.snapshotAt).toLocaleString("vi-VN")}
              </div>
            )}
          </div>
          <Button type="button" variant="secondary" onClick={() => void load()} disabled={loading}>
            {loading ? "Đang tải..." : "Làm mới"}
          </Button>
        </div>

        <p className="subtle" style={{ margin: 0 }}>
          Chỉ hiển thị mã đơn và thời hạn giữ chỗ phục vụ đối soát kho (R18). Không thể tự giải
          phóng giữ chỗ tại màn hình kho.
        </p>

        {error ? (
          <div className="row between wrap" style={{ gap: 8 }}>
            <p className="form-error" role="alert" style={{ margin: 0 }}>
              {error}
            </p>
            <Button type="button" variant="secondary" onClick={() => void load()}>
              Thử lại
            </Button>
          </div>
        ) : loading && !data ? (
          <p className="muted">Đang tải danh sách đơn đang giữ hàng...</p>
        ) : !data || data.lines.length === 0 ? (
          <EmptyState text="Hiện không còn đơn hàng nào đang giữ tồn kho cho sản phẩm này." />
        ) : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Mã đơn hàng</th>
                  <th>Số lượng giữ</th>
                  <th>Bắt đầu giữ</th>
                  <th>Hạn giữ gốc</th>
                  <th>Trạng thái</th>
                </tr>
              </thead>
              <tbody>
                {data.lines.map((line) => {
                  const waitingReconcile =
                    line.requiresReconciliation ||
                    line.priceVerificationStatus === "PENDING_POST_CHECK";
                  return (
                    <tr key={line.reservationId}>
                      <td>
                        <code>{line.orderId}</code>
                      </td>
                      <td>
                        <strong>
                          {line.quantity} {unitLabel(product.unitCode)}
                        </strong>
                      </td>
                      <td>{new Date(line.reservedAt).toLocaleString("vi-VN")}</td>
                      <td>{new Date(line.expiresAt).toLocaleString("vi-VN")}</td>
                      <td>
                        <Badge tone={waitingReconcile ? "amber" : "blue"}>
                          {waitingReconcile ? "Chờ đối soát" : "Đang giữ"}
                        </Badge>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </Modal>
  );
}
