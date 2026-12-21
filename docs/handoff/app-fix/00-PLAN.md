# Kế hoạch: Sửa ứng dụng chạy với dữ liệu thật (`app-fix`)

**Trạng thái:** KẾ HOẠCH, chưa thực thi. Nhánh làm việc dự kiến: `fix/app-real-data` (tách từ `main` @ `e516c98`).

## 0. Quyết định đã chốt (PM, 2026-12-21)

| # | Câu hỏi | Quyết định |
|---|---|---|
| D1 | "Chạy thật" thay thanh toán QR mô phỏng bằng gì | **Bỏ QR, chỉ tiền mặt.** Gỡ khỏi UI, gỡ mock provider và endpoint `/mock/confirm`. Mã QR phía backend order/payment được giữ nhưng không còn lối vào nào (xem T02) |
| D2 | Giảm giá | **Giữ giảm theo dòng, thêm giảm cả hóa đơn** (số tiền hoặc %), áp vào tổng tiền phải thu |
| D3 | Seed sản phẩm | **Thay 30 sản phẩm bằng đúng 10 loại bánh kẹo**. Giữ tenant, nhân viên và khách hàng. Seed qua API để áp mọi rule nghiệp vụ |
| D4 | File xuất hóa đơn | **Trang in, lưu ra PDF bằng trình duyệt** (A4 và 80mm). Không thêm thư viện |

## 1. Vai trò và quy tắc chạy

- **Claude Opus 5.5 (điều phối):** người sửa chính và reviewer cuối. Chia task, review mọi diff trước khi commit, tự chạy lại kiểm chứng.
- **Claude subagent (Sonnet 5.5 / Haiku 5.5):** sửa các task có phạm vi rõ, hoặc quét mã chỉ đọc.
- **Codex (`gpt-6.2-astra`):** chỉ nhận task nhỏ, cơ học, có phạm vi file hẹp.
- **Sandbox Codex:** mỗi task Codex chạy trong một worktree tạm `../RagPOS-codex-Txx`, nhánh `codex/Txx`, bằng `codex exec --sandbox workspace-write`. Ngay khi Claude review xong và cherry-pick vào `fix/app-real-data`, phải **xóa sandbox**: `git worktree remove --force ../RagPOS-codex-Txx`, `git branch -D codex/Txx`, xóa thư mục build và cache tạm trong `%TEMP%` mà Codex tạo ra. Ghi kết quả xóa vào handoff.
- **Handoff:** người thực hiện viết `docs/handoff/app-fix/NN-<tên>.md` **ngay khi task xong**, trước khi chuyển sang task khác. Nếu Codex hết credit trước khi viết, Claude viết thay và ghi rõ điều đó. Mẫu ở §4.
- Mỗi task một commit (Conventional Commits). Chưa push, chưa mở PR nếu PM chưa duyệt.

## 2. Danh sách task

| Task | Nội dung | Thực hiện | Model / effort | Phụ thuộc | Lý do chọn |
|---|---|---|---|---|---|
| T01 | Bỏ label mô phỏng và giả lập | Claude subagent | Sonnet 5.5, medium | — | Nhiều file web nhưng logic đơn giản |
| T02 | Chạy thật: bỏ QR, chỉ tiền mặt | Claude (điều phối) | Opus 5.5, high | T01 | Đụng luồng thanh toán và cấu hình nhiều service |
| T03 | Seed 10 loại bánh kẹo | Codex | gpt-6.2-astra, low | — | Sửa dữ liệu trong một file, cơ học |
| T04 | Hóa đơn: tên SP, đơn giá, thành tiền + giảm giá cả hóa đơn | Claude (điều phối) | Opus 5.5, high | T02 | Migration, đổi cách tính tổng, ảnh hưởng payment và report |
| T05 | Mọi service dùng dữ liệu thật, seed vào DB | Claude subagent | Sonnet 5.5, high | T01, T03, T04 | Nối Overview và Báo cáo vào API, seed đơn hàng mẫu |
| T06 | Quét và nối các service | Quét: Claude subagent (Explore); sửa: Claude (điều phối) | Haiku 5.5, medium (quét); Opus 5.5, high (sửa) | T02, T04, T05 | Quét rộng thì rẻ, còn sửa liên service cần quyết định |
| T07 | Định dạng file xuất hóa đơn theo section | Claude subagent | Sonnet 5.5, medium | T04 | UI in, cần dữ liệu cửa hàng và nhân viên |
| T08 | Script build: full, seed, build nhanh | Codex | gpt-6.2-astra, medium | T03, T05 | Script và cấu hình, phạm vi `scripts/**` |
| T09 | Review tổng và kiểm thử E2E | Claude (điều phối) | Opus 5.5, high | T01–T08 | Chốt chất lượng trước khi trình PM |

Thứ tự chạy: **T01 → T02 → T04 → T07**. T03 chạy song song từ đầu (Codex). Sau đó **T05 → T06 → T08 → T09**.

## 3. Chi tiết từng task

### T01. Bỏ label mô phỏng và giả lập
- **Phạm vi:** `web/**` (không đụng logic thanh toán, phần đó thuộc T02).
- **Việc:**
  - Bỏ chữ "mô phỏng", "giả lập", "demo" hiển thị cho người dùng: `features/returns/screen.tsx:623` ("QR mô phỏng"), các chuỗi tương tự khác.
  - Gỡ `DemoProvider` khỏi `app/layout.tsx`. Đánh dấu các consumer còn lại (`features/overview/screen.tsx`, `features/reports/report-data.ts`) để T05 nối API. Trong T01 chỉ bỏ nhãn và fixture hiển thị, không để màn hình trắng: tạm hiện `EmptyState`.
  - Gỡ trang `/demo` và prefix `/demo` trong `features/session/provider.tsx`. Gỡ CSS `.demo-grid` và `.mock-box` nếu không còn dùng.
- **Kiểm chứng:** `grep -riE "mô phỏng|giả lập|demo|mock" web/app web/features web/components` không còn chuỗi hiển thị cho người dùng. `npm run lint`, `npm test`, `npm run build` đều PASS.

### T02. Chạy thật: bỏ QR, chỉ tiền mặt (D1)
- **Phạm vi:** `web/features/sales/**`, `web/app/(workspace)/sales/page.tsx`, `web/proxy.ts`, `services/payment-service/**` (mock), `compose*.yaml`, `.env.example`, `cloud.env.example`.
- **Việc:**
  - Sales screen: bỏ nút "Tạo mã QR mô phỏng", khối "QR mô phỏng · Không chuyển tiền thật", nút "Mô phỏng ngân hàng xác nhận", prop `mockEnabled`. Bỏ `pos.qr`, `pos.cancelQr`, `pos.simulate`. Giữ `pos.status` nếu luồng tiền mặt còn dùng.
  - `proxy.ts`: bỏ `PAYMENT_MOCK_CONFIRM_PATH` và matcher `/api/payments/:paymentId/mock/confirm`.
  - payment-service: gỡ `MockVietQrProvider`, endpoint mock confirm và cờ `mock-enabled`. Gỡ `PAYMENT_MOCK_ENABLED` khỏi compose và env template.
  - Backend QR của order-service (`QrCheckout*`, scheduler) **giữ nguyên** (scheduler mặc định đã tắt). Nếu payment-service không còn provider nào, endpoint tạo QR phải trả lỗi rõ ràng (503 `QR_INTEGRATION_UNAVAILABLE`), không được crash khi khởi động.
- **Kiểm chứng:** `mvnw test` của payment-service và order-service PASS. Web lint, test, build PASS. Chạy thật một đơn tiền mặt qua UI tới `COMPLETED`.

### T03. Seed 10 loại bánh kẹo (D3), Codex low
- **Phạm vi:** chỉ `scripts/seed-demo.mjs`.
- **Việc:** thay mảng `PRODUCTS` bằng đúng 10 sản phẩm thuộc danh mục "Bánh kẹo" (ví dụ: Oreo, Chocopie, Cosy, AFC, Kitkat, Alpenliebe, Mentos, Halls, bánh quy Danisa, kẹo dừa Bến Tre). Mỗi dòng có SKU `BK-001..010`, barcode 13 số hợp lệ, giá thật thị trường, đơn vị thuộc 10 mã cố định (`goi`, `hop`, `tui`...), tồn đầu và ngưỡng tối thiểu. Danh mục thu lại còn những cái thực sự dùng. Sửa comment đầu file ("30 products" thành "10 products").
- **Kiểm chứng:** `node --check scripts/seed-demo.mjs`. Chạy seed trên stack local hai lần: lần 2 không tạo trùng.
- **Sau khi xong:** Claude review diff, cherry-pick, **xóa sandbox**, viết handoff `03-seed-banh-keo.md`.

### T04. Hóa đơn và giảm giá cả hóa đơn (D2)
- **Phạm vi:** `services/order-service/**`, `infra/postgres/sql/05_sales.sql` + migration mới trong `infra/postgres/migrations`, `web/features/sales/**`, `web/features/invoices/**`, `web/types/order.ts`. Nếu payload sự kiện đổi: thêm `services/report-service/**`.
- **Việc:**
  - DB: thêm `orders.order_discount_type` (`AMOUNT|PERCENT`, null) và `orders.order_discount_value`. `discount_amount` = tổng giảm theo dòng + giảm hóa đơn. Ràng buộc: tổng sau giảm ≥ 0, % trong [0, 100].
  - API: `PUT /api/orders/{id}/discount` `{type, value}` (chỉ ở DRAFT, quyền giống giảm theo dòng), `DELETE` để bỏ. `GET /api/orders/{id}` trả thêm `orderDiscount` và các trường phân tách: `lineDiscountAmount`, `orderDiscountAmount`.
  - Tính lại `total_amount` ở mọi chỗ cập nhật dòng (`DraftOrderLinesPersistence`, `DraftOrderPersistence`). Số tiền gửi sang payment khi thanh toán tiền mặt phải là tổng **sau** giảm.
  - UI bán hàng: bảng giỏ có cột **Tên sản phẩm, Đơn giá, SL, Giảm (dòng), Thành tiền**. Thêm ô "Giảm giá hóa đơn" (số tiền hoặc %). Phần tổng hiện Tiền hàng, Giảm theo dòng, Giảm hóa đơn, **Khách phải trả**.
- **Kiểm chứng:** test mới cho cách tính tổng (giảm theo tiền, theo %, cộng với giảm dòng, giảm vượt tổng thì bị chặn) và test web cho UI. Toàn bộ `mvnw test` của order-service PASS (bật PG bằng `SALES_TEST_JDBC_URL`). Thanh toán tiền mặt một đơn có giảm giá: số trong payment và report khớp.

### T05. Mọi service dùng dữ liệu thật, seed vào DB
- **Phạm vi:** `web/features/overview/**`, `web/features/reports/**`, xóa `web/features/demo/**`, `scripts/seed-demo.mjs` (phần đơn hàng), report-service nếu thiếu endpoint.
- **Việc:**
  - Tổng quan và Báo cáo đọc từ report-service (`ReportController`) và từ order/inventory API. Xóa `DEMO_TODAY`, `REPORT_RECORDS` và thư mục `features/demo`.
  - Quét lần cuối các mock và fixture còn lại trong `services/*/src/main` và `web/` (ví dụ `Phase1OutboxEventPublisher`) rồi thay bằng bản thật hoặc ghi lý do giữ.
  - Mở rộng seed: tạo khoảng 15 đơn tiền mặt đã `COMPLETED` (vài đơn có giảm giá dòng và giảm hóa đơn) do Thu ngân tạo, để Tổng quan và Báo cáo có dữ liệu thật. Vẫn idempotent.
- **Kiểm chứng:** sau seed, Tổng quan và Báo cáo hiện số khớp với truy vấn DB (`scripts/check-database.ps1` hoặc SQL tay). Không còn import tới `features/demo`.

### T06. Quét và nối các service
- **Bước 1 (Haiku 5.5, Explore, chỉ đọc):** lập bảng web → gateway route → service → endpoint cho mọi lời gọi trong `web/features/*/api.ts`. Kèm danh sách URL client nội bộ (`*_SERVICE_URL`) và luồng sự kiện outbox → report. Đánh dấu các chỗ 404, chưa cấu hình hoặc chưa có consumer.
- **Bước 2 (Opus 5.5):** sửa các lỗ hổng tìm được (route gateway, biến môi trường compose, include-paths bảo mật, consumer sự kiện).
- **Kiểm chứng:** `scripts/e2e.ps1` và `e2e-smoke.mjs` PASS trên stack local mới seed. Bảng nối service đưa vào handoff.

### T07. Định dạng file xuất hóa đơn
- **Phạm vi:** `web/features/invoices/**`, CSS in trong `web/app/globals.css`. Nếu thiếu API lấy thông tin cửa hàng hoặc tên nhân viên thì thêm endpoint đọc tối thiểu ở authentication-service.
- **Việc:** tạo component `PrintableInvoice` dùng `@media print`, chia 4 section:
  1. **Thông tin cửa hàng:** tên, địa chỉ, MST (tenant).
  2. **Nhân viên xuất hóa đơn:** họ tên người tạo đơn (`createdBy`), thời gian, mã đơn.
  3. **Danh sách hàng:** STT, Tên sản phẩm, SL, Đơn giá, Giảm, Thành tiền.
  4. **Tổng:** Tiền hàng, Tổng giảm giá (dòng + hóa đơn), **Thành tiền**, tiền khách đưa và tiền thừa.
  - Nút "In / Lưu PDF". Hai khổ in A4 và 80mm (chọn qua class).
- **Kiểm chứng:** test web render đủ 4 section. Kiểm tra bằng mắt print preview (ảnh chụp đính vào handoff).

### T08. Script build: full, seed, build nhanh, Codex medium
- **Phạm vi:** `scripts/**`, `README.md` (mục chạy local).
- **Việc:** thêm tham số cho cả `start-local.ps1` và `start-local.sh`:
  - `-Full` / `--full`: build lại toàn bộ image (`up --build`), chờ healthy, kiểm DB rồi **tự chạy seed**.
  - `-Seed` / `--seed`: chỉ chạy `seed-demo.mjs` lên stack đang chạy.
  - Mặc định (build nhanh sau lần đầu): `up -d --wait` không `--build`. Có thể chỉ rebuild service chỉ định: `-Service web,order-service` thì chạy `up --build -d <svc>`.
  - Lần đầu, nếu chưa có `.env.local-db` hoặc chưa có image, tự chuyển sang `-Full`.
- **Kiểm chứng:** chạy cả ba chế độ trên máy local và ghi thời gian. `shellcheck` cho `.sh` nếu có. README cập nhật đúng lệnh.
- **Sau khi xong:** Claude review, cherry-pick, **xóa sandbox**, viết handoff `08-scripts.md`.

### T09. Review tổng và E2E
- Chạy `/code-review` mức high trên toàn bộ nhánh, rồi sửa các phát hiện xác nhận được.
- Chạy full: `start-local -Full`, sau đó đăng nhập Thu ngân, bán một đơn có giảm giá hóa đơn, in hóa đơn, xem Báo cáo cập nhật.
- Viết `00-SUMMARY.md` gồm bảng phân công thực tế, kết quả và các mục cần PM duyệt.

## 4. Mẫu handoff (`NN-<tên>.md`)

```markdown
# Handoff NN (Txx): <tên task>

- **Trạng thái:** DONE | PARTIAL | BLOCKED · <ngày> · nhánh `fix/app-real-data` · commit `<sha>`
- **Người thực hiện:** <Claude Opus/Sonnet/Haiku | Codex gpt-6.2-astra> · effort <...>
- **Reviewer:** Claude Opus 5.5 (<đã review diff / đã chạy lại kiểm chứng>)
- **Sandbox Codex:** <đã xóa worktree `../RagPOS-codex-Txx`, nhánh `codex/Txx`, thư mục tạm ...> | không áp dụng

## 1. File thay đổi
| File | Loại | Ghi chú |

## 2. Thay đổi hành vi / API

## 3. Kiểm chứng
<lệnh đã chạy và kết quả, số test PASS/FAIL>

## 4. Ngoài phạm vi / rủi ro / việc cho task sau
```
