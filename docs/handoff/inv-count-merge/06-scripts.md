# 06 - Scripts (seed-demo, e2e-smoke) chạy theo backend OURS

## Trạng thái
- Sửa 3 file: `scripts/lib/ragpos-client.mjs`, `scripts/seed-demo.mjs`, `scripts/e2e-smoke.mjs`. Không đụng backend, web, compose, CI. Không ghi index/HEAD (phần sửa nằm ở working tree, file vẫn `AM`).
- `node --check` sạch cả 3 file.
- Chạy thật trên stack cô lập (project Compose `ragpos_scr`, cổng 19xxx, bản sao `scripts/e2e.sh` đổi tên project/cổng/thư mục state; thêm `rag-service` cho bước luật). Stack được build lại sau khi `FindOrder.Item` có `orderItemId`. Đã `down -v`, không còn container/volume `ragpos_scr`.
- Không phải của task này: `scripts/e2e_flow.py` (M) và `scripts/__pycache__/` (untracked) trong working tree.

## Kết quả chạy
| Lệnh | Kết quả |
|---|---|
| `node scripts/seed-demo.mjs` (lần 1) | PASS: tenant + 3 nhân sự, 5 danh mục, 30 sản phẩm có tồn đầu kỳ, 30 ngưỡng, 4 khách |
| `node scripts/seed-demo.mjs` (lần 2) | PASS, idempotent: "0 sản phẩm mới, 0 ngưỡng đã đặt, 0 khách hàng mới" |
| `node scripts/e2e-smoke.mjs` | PASS 15/15 bước, gồm trả hàng dùng `orderItemId` từ API, kiểm kê + điều chỉnh, hỏi đáp luật (có trích dẫn) |

Cách chạy: `E2E_GATEWAY_URL=http://127.0.0.1:19080 E2E_ADMIN_PASSWORD=<mật khẩu admin bootstrap> node scripts/e2e-smoke.mjs` (hoặc `--base-url`, `--admin-password`, hoặc `BOOTSTRAP_ADMIN_PASSWORD` trong `.env.local-db`). Stack cần `BOOTSTRAP_ADMIN_PASSWORD` cho auth-service (`scripts/e2e.sh up` tự thêm qua override).

## `ragpos-client.mjs`
| Cũ | Mới | Lý do |
|---|---|---|
| Chỉ gửi cookie | Gửi thêm `Authorization: Bearer <ragpos_access_token>` | order/payment/return chỉ đọc header Authorization; gateway không đổi cookie thành header |
| `get/post/put` | Thêm `patch` | `PATCH /orders/{id}/items/{productId}` |
| `RAGPOS_BASE_URL`, `BOOTSTRAP_ADMIN_*` | Nhận thêm `E2E_GATEWAY_URL`, `E2E_ADMIN_PASSWORD`, `E2E_ADMIN_EMAIL` | dùng chung biến với `scripts/e2e.sh` |

## `seed-demo.mjs`: ánh xạ cũ -> mới
| Bước | Cũ | Mới |
|---|---|---|
| Duyệt tenant | `POST /admin/tenants/{id}/approve` không body | thêm body `{}` |
| Tạo nhân sự | `role`, `confirmTemporaryPassword` | `roleCode`, bỏ confirm (khớp `CreateStaffRequest`) |
| Danh mục | `POST /api/categories` | thêm `Idempotency-Key` (dùng chỉ số, header phải ASCII) |
| Sản phẩm | body có `quantityScale`, `currency`; không key | bỏ 2 trường (scale suy ra từ đơn vị), thêm `Idempotency-Key`, thêm `initialQuantity` = tồn đầu kỳ; liệt kê `size=100` (trần của API) |
| Đơn vị tính | `gói`, `hộp`, `túi`, `cuộn`, `vỉ`, `lốc`, `cái`, `tuýp`, `cục` | product-service chỉ nhận 10 mã cố định: đổi sang `goi`, `hop`, `tui`, `cai`, `bo`; `kg` giữ (scale 3) |
| Tồn đầu kỳ | `POST /inventory/stock-in` | bỏ; tồn đầu kỳ đi cùng `initialQuantity`, script chờ `balanceInitialized` và đủ số lượng (không nhập đôi) |
| Ngưỡng | `PUT /balances/{id}/minimum` | `PUT /balances/{id}/threshold` + `Idempotency-Key`, chỉ đặt khi khác giá trị hiện có |
| Khách hàng | `found.items`, gửi `email: ""` | dùng `rows()`, bỏ trường rỗng |
| Chính sách giảm giá | `PUT /api/discounts/policy` | BỎ (backend không có) |

## `e2e-smoke.mjs`: ánh xạ cũ -> mới
| Bước | Cũ | Mới |
|---|---|---|
| Nhân sự | `role` / `created.role` | `roleCode` / `created.roleCode` |
| Sản phẩm | `quantityScale`, `currency`, không key | bỏ 2 trường, thêm `Idempotency-Key`; cola `lon`, gạo `kg` |
| Nhập kho | `POST /inventory/stock-in {productId,quantity,reason}` | `POST /inventory/vouchers/stock-in {reasonCode:NEW_PURCHASE, lines[]}`; replay trả cùng `voucherId` |
| Xuất kho | `POST /inventory/stock-out` | `POST /inventory/vouchers/stock-out {reasonCode:DAMAGED, reasonDetail, lines[]}` |
| Ngưỡng / cảnh báo | `/minimum`, `?lowStock=true` | `/threshold` (+ key), `?underThreshold=true` |
| Lịch sử kho | `/inventory/transactions` | `/inventory/ledger/stock` (`movementType=ADJUSTMENT`) |
| Tạo đơn | kiểm `status` và số đơn `HD-...` | trả `{orderId, orderNumber, createdBy}`; trạng thái đọc từ `GET /orders/{id}`; số đơn thực tế `POS-<uuid>` nên chỉ kiểm tồn tại |
| Gắn khách | `customerId` trong order | `PUT .../customer` trả `{orderId, customerId}`, đọc lại `GET .../customer`; khách không tồn tại -> 404 |
| Thêm/sửa hàng | `POST /items` trả order | `POST /items` 204; thêm `PATCH /items/{productId}` và `DELETE /items/{productId}` |
| Giảm giá | `PUT /orders/{id}/discount {type,value}` + policy | `PUT /orders/{id}/items/{productId}/discount {amount}` do Chủ hộ (`sales.discount.manage`); Thu ngân 403; vượt giá trị dòng 400. Tổng mới: 78.000 - 3.000 = 75.000 |
| Xác nhận | `POST /confirm {expectedTotal}` | `POST /confirm` 204, không `expectedTotal`; bỏ kiểm "tổng lệch 409" |
| QR | `POST /payments {method:QR}` -> `checkout.payment` | `POST /payments/qr` (+ key) -> `{paymentId, qrPayload, amount, status}`; `GET /payment-status` -> `{orderStatus, status}` |
| Mock xác nhận | fork admin, fallback cashier | `POST /payments/{id}/mock/confirm` bằng Chủ hộ |
| Tiền mặt | `POST /payments {method:CASH, cashReceived}` | `POST /payments/cash {cashReceived}` (+ key, 204); thêm kiểm `GET /receipt` (thối 30.000). Thiếu tiền 400, gọi lại cùng key chạy được |
| Hủy đơn | trả order | `POST /cancel {reason}` 204, đọc lại trạng thái |
| Báo cáo | đúng ngày hôm nay | khoảng hôm qua..mai (tránh lệch múi giờ server) |
| Trả hàng | `orderItemId` từ `completed.order.items` | `orderItemId` ở `GET /orders/{id}` `items[]` (đã thêm vào `FindOrder.Item`), không còn đọc DB |
| Nhận hàng trả | `POST /return-receipts` rồi `POST /{id}/confirm` | chỉ `POST /return-receipts` (+ key, `lines[]`), ghi RETURN_IN ngay; gửi lại cùng key không nhập đôi; Thu ngân 403 |
| Kiểm kê | `POST /inventory/counts {productId,countedQuantity}` | phiên: `POST /counts/sessions` -> `/{id}/preview` -> `/{id}/submit {actualQuantity, reasonCode, note}`; submit tự tạo yêu cầu điều chỉnh PENDING (`adjustmentId`) |
| Tạo điều chỉnh | `POST /inventory/adjustments` | BỎ (không có POST tạo; yêu cầu sinh từ submit). Bỏ kiểm "trùng yêu cầu 409" và "Chủ hộ tự duyệt yêu cầu của mình" |
| Duyệt / từ chối | `approve {note}` -> `{adjustment, transaction, balance}`; `reject {note}` | `approve` (+ key) trả phẳng `{status, onHandBefore, onHandAfter, replayed}`; `reject {decisionReason}` (+ key). Gạo: phiên kiểm kê thứ hai rồi Chủ hộ từ chối |
| Lịch sử đơn | `GET /orders/{id}/detail` | `GET /orders/{id}/history` (chỉ kiểm có nhật ký) |
| Luật | đòi `answerStatus ANSWERED`, `OUT_OF_SCOPE`, `messageCount` | chỉ kiểm có kết quả tìm, có trích dẫn, hội thoại được lưu; bỏ qua nếu gateway trả 5xx (không có rag-service trong stack) |

## Bước bị bỏ (không có tương đương)
1. Chính sách giảm giá (`/api/discounts/policy`) ở seed và smoke; thay bằng giảm giá theo dòng của Chủ hộ.
2. Xác nhận đơn với `expectedTotal` lệch.
3. `reopen`, `GET /orders/{id}/detail`.
4. Xác nhận phiếu nhận hàng trả (`/confirm`).
5. `POST /inventory/counts`, `POST /inventory/adjustments` kiểu cũ; kiểm "một sản phẩm một yêu cầu chờ"; Chủ hộ tự duyệt yêu cầu của mình.
6. Kiểm `answerStatus`/`OUT_OF_SCOPE` của trợ lý luật; `stockOperationId` ở đơn hoàn tất; số đơn dạng `HD-...`.

## Ghi chú
- Idempotency-Key bắt buộc ở nhiều endpoint (sản phẩm, danh mục, phiếu kho, ngưỡng, phiên/kiểm kê, duyệt/từ chối điều chỉnh, return-receipts, thanh toán, tạo đơn, tạo phiếu trả) và phải là ASCII.
- Smoke yêu cầu order-service có `orderItemId` trong `GET /api/orders/{id}`; với image cũ, bước 09 sẽ FAIL ở assert đầu tiên.

## Đoạn cho README
> `scripts/seed-demo.mjs` tạo dữ liệu demo qua gateway (idempotent): hộ "Tạp hóa Hoa Mai" đã duyệt, Chủ hộ + Quản lý + Thu ngân + Nhân viên kho (mật khẩu và PIN in ra cuối lệnh), 5 danh mục, 30 sản phẩm có tồn đầu kỳ và ngưỡng cảnh báo, 4 khách hàng; không có chính sách giảm giá vì backend không có. `scripts/e2e-smoke.mjs` chạy luồng nghiệp vụ qua gateway trên một hộ mới mỗi lần (đăng ký/duyệt, nhân sự + PIN, sản phẩm, khách, phiếu nhập/xuất, đơn + giảm giá theo dòng, QR và tiền mặt, báo cáo, trả hàng, kiểm kê + điều chỉnh, hỏi đáp luật) và thoát 0 khi PASS. Cả hai cần Node 20+ và stack đang chạy (`PAYMENT_MOCK_ENABLED=true`; rag-service nếu muốn chạy bước luật, thiếu thì bước đó được bỏ qua); truyền `--base-url` và `--admin-password` hoặc đặt `BOOTSTRAP_ADMIN_PASSWORD` (hay `E2E_GATEWAY_URL` / `E2E_ADMIN_PASSWORD`). Luồng đầy đủ hơn, tự dựng stack cô lập, vẫn là `scripts/e2e.sh`.
