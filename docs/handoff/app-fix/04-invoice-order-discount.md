# Handoff 04 (T04): Hóa đơn (tên SP, đơn giá, thành tiền) và giảm giá cả hóa đơn

- **Trạng thái:** DONE · 2026-12-21 · nhánh `fix/app-real-data` · commit: xem `git log -- docs/handoff/app-fix/04-invoice-order-discount.md`
- **Người thực hiện:** Claude Opus 5.5 (điều phối) · effort high
- **Reviewer:** Claude Opus 5.5 (tự review diff, chạy lại toàn bộ kiểm chứng ở §3)
- **Sandbox Codex:** không áp dụng

## 1. Thiết kế

- Giữ giảm theo dòng như cũ, thêm **giảm cả hóa đơn**: `AMOUNT` (số tiền) hoặc `PERCENT` (% của tiền còn lại sau giảm dòng). Chỉ sửa khi đơn ở `DRAFT`. Quyền dùng chung với giảm dòng là `sales.discount.manage` (Chủ hộ, Quản lý).
- Số tiền giảm hóa đơn được **phân bổ vào từng dòng** (`order_items.order_discount_share`), tỷ lệ theo tiền dòng sau giảm dòng, làm tròn đến xu theo phương pháp dư lớn nhất. Tổng các phần bằng đúng số giảm, và không dòng nào bị âm. Phân bổ lại sau **mọi** thay đổi của đơn nháp.
- Hệ quả:
  - `line_total_amount` = gộp − giảm dòng − phần giảm hóa đơn, đúng số khách trả cho dòng.
  - Hoàn tiền trả hàng (`ManageReturns.refundFor` dựa trên `line_total_amount`), sự kiện `OrderCompleted` và báo cáo theo sản phẩm đều tự đúng.
  - `orders.discount_amount` = tổng giảm (dòng + hóa đơn), nên `total_amount` (cột generated), số tiền thu tiền mặt và báo cáo doanh thu không phải sửa.
- PERCENT với VND làm tròn HALF_UP đến đồng; tiền tệ khác làm tròn đến xu.
- Giảm hóa đơn lớn hơn tiền còn lại sau giảm dòng → `409`. Áp dụng cả khi việc sửa hoặc xóa dòng làm số giảm `AMOUNT` vượt tổng: thao tác bị từ chối, giống quy tắc giảm dòng cũ. Muốn sửa thì bỏ hoặc hạ giảm giá trước.

## 2. File thay đổi

| File | Loại | Ghi chú |
|---|---|---|
| `infra/postgres/sql/05_sales_order_discount.sql` | mới | DDL: `orders.order_discount_type/value` + CHECK cặp giá trị (PERCENT ≤ 100); `order_items.order_discount_share`; tạo lại cột generated `line_total_amount` và CHECK `line_discount + share ≤ gross` |
| `infra/postgres/migrations/sales_db/002_order_discount.sql` | mới | Migration có kiểm phiên bản (`ragpos_meta.schema_migrations`), gọi file DDL trên bằng `\ir`. Dữ liệu cũ giữ nguyên (share mặc định 0) |
| `infra/postgres/checks/verify.psql` | sửa | Số cột `orders` 20→22, `order_items` 16→17, kiểm kiểu 3 cột mới |
| `order-service .../command/EditDraftOrder.java` | sửa | `setOrderDiscount`, `clearOrderDiscount`, hàm thuần `orderDiscountAmount`, `allocate`; tách validate số tiền giảm ra `discountValue` (dùng chung với giảm dòng, thông báo lỗi giữ nguyên) |
| `.../persistence/DraftOrderLinesPersistence.java` | sửa | `setOrderDiscount`, `reallocateOrderDiscount` gọi trong `saveChange`; reset share của dòng bị sửa trong cùng câu UPDATE (CHECK chạy ngay từng câu); `discount_amount` = SUM(giảm dòng + share); lịch sử `SET_ORDER_DISCOUNT` / `CLEAR_ORDER_DISCOUNT` |
| `.../persistence/OrderLifecyclePersistence.java` | sửa | Kiểm tổng khi xác nhận tính cả share |
| `.../persistence/DraftOrderPersistence.java`, `query/FindOrder.java` | sửa | `GET /api/orders/{id}` trả thêm `lineDiscountAmount`, `orderDiscountType`, `orderDiscountValue`, `orderDiscountAmount`; mỗi dòng thêm `orderDiscountShare` |
| `.../web/OrderDiscountController.java` | mới | `PUT /api/orders/{id}/discount` `{type, value}` và `DELETE` |
| order-service tests | sửa/mới | 4 integration test nạp thêm DDL mới; `EditDraftOrderDiscountTests` (3 unit test phân bổ và làm tròn); `spreadsTheOrderDiscountOverLinesAndCollectsTheNetTotal` (integration) |
| `web/types/order.ts`, `web/features/sales/api.ts` | sửa | Kiểu và API mới |
| `web/features/sales/screen.tsx` | sửa | Giỏ hàng thành bảng **Tên sản phẩm · Đơn giá · SL · Giảm · Thành tiền**. Tóm tắt có Tiền hàng, Giảm theo dòng, Giảm hóa đơn (kèm %), **Khách phải trả**. Form "Giảm giá hóa đơn" (đ / %, Áp dụng, Bỏ giảm) chỉ hiện khi có quyền và đơn là nháp |
| `web/features/invoices/screens.tsx` | sửa | Chi tiết hóa đơn: Thành tiền dòng = gộp − giảm dòng; tổng tách Giảm theo dòng và Giảm hóa đơn. Bố cục in để T07 |
| `web/tests/pos-flow.test.tsx` | sửa | Fixture đủ trường; test bảng cột và gửi `PUT /discount` |
| `scripts/e2e-smoke.mjs` | sửa | Bước [11] thêm giảm hóa đơn 10%: Thu ngân 403, vượt tổng 409, sửa sau xác nhận 409, thu 18.000 (thối 32.000), báo cáo tăng đúng 18.000 |
| `docs/api-contracts.md` | sửa | Endpoint và trường mới |

## 3. Kiểm chứng

| Lệnh | Kết quả |
|---|---|
| `order-service`: `./mvnw -B -q clean test` với `SALES_TEST_JDBC_URL` (PG 16 tạm, container `t04-pg` đã xóa) | **99 test, 0 lỗi, 0 skip** (95 cũ + 4 mới) |
| `web`: lint, `tsc --noEmit`, `vitest run`, `build` | PASS; 56 test |
| Stack local: migration `002_order_discount` chạy tay trên volume cũ | áp dụng OK; chạy lại thì in "already applied; skipped" |
| `checks/verify.psql`, `checks/smoke.psql` | PASS (63 bảng sau migration) |
| Rebuild `order-service` + `web`, `node scripts/e2e-smoke.mjs` | **PASS** (bao gồm kịch bản giảm hóa đơn ở bước [11]) |

Ví dụ trong test tích hợp: dòng A 25.000 giảm dòng 5.000, dòng B 10.000; giảm 10% = 3.000 chia 2.000 / 1.000 → phải thu 27.000. Đổi B lên 2 → giảm 4.000 chia 2.000 / 2.000 → 36.000. Thu tiền mặt gửi payment đúng 36.000; tổng `line_total_amount` trong `OrderCompleted` = 36.000.

## 4. Ngoài phạm vi / rủi ro / việc cho task sau

- **Volume DB cũ** cần chạy migration tay (README trong `infra/postgres/migrations`). Lệnh trong Git Bash cần `MSYS_NO_PATHCONV=1`:
  `docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d sales_db -v ON_ERROR_STOP=1 -f /db/migrations/sales_db/002_order_discount.sql`. Volume mới tự chạy qua initdb. T08 nên đưa bước này vào script.
- `infra/postgres/schema-catalogue.json` (danh mục trích từ Word) chưa ghi 3 cột mới. Đây là tài liệu đặc tả gốc, để PM quyết định.
- Thông báo lỗi 409/400 của order-service là tiếng Anh (giống các lỗi giảm dòng cũ); UI hiện nguyên văn.
- `scripts/e2e_flow.py` chưa có kịch bản giảm hóa đơn (T06 chạy toàn bộ e2e).
- T07 dùng các trường `lineDiscountAmount` và `orderDiscountAmount` cho bản in.
