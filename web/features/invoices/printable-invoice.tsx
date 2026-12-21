import { formatMoney } from "@/lib/format";
import type { Receipt } from "@/features/sales/api";
import type { Order } from "@/types/order";
import type { InvoiceHeader } from "./api";

export type PaperSize = "a4" | "80mm";

/** `@page` cannot be scoped by class, so the chosen paper writes its own rule. 80mm: one tall roll page. */
const PAGE_RULES: Record<PaperSize, string> = {
  a4: "@page { size: A4; margin: 12mm; }",
  "80mm": "@page { size: 80mm 297mm; margin: 4mm; }",
};

function dateTime(value: string) {
  return new Date(value).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" });
}

/** The invoice as printed or saved to PDF from the browser: store, issuer, lines, totals. */
export function PrintableInvoice({ order, receipt, header, paper, fallbackStoreName }: {
  order: Order;
  receipt: Receipt;
  header?: InvoiceHeader;
  paper: PaperSize;
  fallbackStoreName?: string | null;
}) {
  return <article className={"invoice-print paper-" + paper} aria-label="Hóa đơn in">
    <style>{PAGE_RULES[paper]}</style>
    <section className="invoice-store" aria-label="Thông tin cửa hàng">
      <h2>{header?.businessName ?? fallbackStoreName ?? "Cửa hàng"}</h2>
      {header?.address && <p>Địa chỉ: {header.address}</p>}
      {header?.taxCode && <p>MST: {header.taxCode}</p>}
      <h3>HÓA ĐƠN BÁN HÀNG</h3>
    </section>

    <section className="invoice-issuer" aria-label="Nhân viên xuất hóa đơn">
      <p>Mã đơn: <strong>{order.orderNumber}</strong></p>
      <p>Thời gian: {dateTime(receipt.completedAt)}</p>
      <p>Nhân viên: {header?.issuedByName ?? "—"}</p>
    </section>

    <section className="invoice-lines" aria-label="Danh sách hàng">
      <table>
        <thead><tr><th>STT</th><th>Tên sản phẩm</th><th>SL</th><th>Đơn giá</th><th>Giảm</th><th>Thành tiền</th></tr></thead>
        <tbody>{order.items.map((item, index) => <tr key={item.orderItemId}>
          <td>{index + 1}</td>
          <td>{item.name}</td>
          <td>{item.quantity} {item.unit}</td>
          <td>{formatMoney(item.unitPrice)}</td>
          <td>{item.discountAmount ? formatMoney(item.discountAmount) : "—"}</td>
          <td>{formatMoney(item.grossAmount - item.discountAmount)}</td>
        </tr>)}</tbody>
      </table>
    </section>

    <section className="invoice-totals" aria-label="Tổng">
      <div>Tiền hàng <span>{formatMoney(order.grossAmount)}</span></div>
      <div>Tổng giảm giá <span>{formatMoney(order.discountAmount)}</span></div>
      {order.discountAmount > 0 && <div className="invoice-note">
        Giảm theo dòng {formatMoney(order.lineDiscountAmount)} · Giảm hóa đơn
        {order.orderDiscountType === "PERCENT" ? ` (${order.orderDiscountValue}%)` : ""} {formatMoney(order.orderDiscountAmount)}
      </div>}
      <div className="invoice-grand">Thành tiền <strong>{formatMoney(order.totalAmount)}</strong></div>
      {receipt.cashReceived != null && <>
        <div>Tiền khách đưa <span>{formatMoney(receipt.cashReceived)}</span></div>
        <div>Tiền thừa <span>{formatMoney(receipt.cashChange ?? 0)}</span></div>
      </>}
      <p className="invoice-foot">Cảm ơn quý khách!</p>
    </section>
  </article>;
}
