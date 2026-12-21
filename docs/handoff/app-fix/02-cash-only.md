# Handoff 02 (T02): Chạy thật, bỏ QR, chỉ thu tiền mặt

- **Trạng thái:** DONE · 2026-12-21 · nhánh `fix/app-real-data` · commit: xem `git log -- docs/handoff/app-fix/02-cash-only.md`
- **Người thực hiện:** Claude Opus 5.5 (điều phối) · effort high
- **Reviewer:** Claude Opus 5.5 (tự review diff, chạy lại toàn bộ kiểm chứng ở §3)
- **Sandbox Codex:** không áp dụng

## 1. File thay đổi

| File | Loại | Ghi chú |
|---|---|---|
| `web/features/sales/screen.tsx` | sửa | Bỏ khối "QR mô phỏng", nút "Tạo mã QR mô phỏng", "Mô phỏng ngân hàng xác nhận", "Hủy QR", prop `mockEnabled`. Nếu đơn còn một payment PENDING cũ (tạo trước khi đổi) thì hiện thông báo chờ và khóa thu tiền mặt; scheduler hết hạn QR của payment-service sẽ đóng nó sau tối đa 10 phút |
| `web/features/sales/api.ts` | sửa | Bỏ `pos.qr`, `pos.cancelQr`, `pos.simulate` |
| `web/app/(workspace)/sales/page.tsx` | sửa | Bỏ `mockEnabled` |
| `web/proxy.ts` | sửa | Bỏ rewrite `POST /api/payments/:id/mock/confirm` |
| `web/app/globals.css` | sửa | Bỏ `.mock-box` (không còn dùng) |
| `web/package.json`, `package-lock.json` | sửa | Gỡ `qrcode.react` (chỉ màn bán hàng dùng) |
| `web/tests/pos-flow.test.tsx`, `web/tests/proxy.test.ts` | sửa | Bỏ test QR/mock; thêm test "chỉ tiền mặt, không có QR" và "payment cũ PENDING khóa tiền mặt"; proxy không rewrite đường mock |
| `services/payment-service/.../provider/MockVietQrProvider.java` | **xóa** | |
| `.../application/command/QrPayments.java` | sửa | Provider là `Optional`; bỏ `simulate` và cờ `mock-enabled`. Không có provider: tạo QR trả `503 QR_INTEGRATION_UNAVAILABLE` (sau khi validate input, trước idempotency/DB), webhook trả `404 UNKNOWN_PROVIDER` |
| `.../adapter/out/persistence/JdbcQrPaymentStore.java` | sửa | Provider là `Optional` (service khởi động được khi không có provider) |
| `.../adapter/in/web/QrPaymentController.java` | sửa | Bỏ `POST /api/payments/{id}/mock/confirm` và `/mock/fail` |
| `.../port/out/PaymentProviderPort.java`, `configuration/OpenApiConfig.java`, `resources/application.yaml` | sửa | Bỏ chữ "mock", bỏ `ragpos.payment.mock-enabled` |
| `src/test/.../provider/TestVietQrProvider.java` | **mới (test)** | Bản chuyển từ mock sang test sources, không phải `@Component`; test tự đăng ký qua `@TestConfiguration` |
| `QrPaymentsTests`, `QrPaymentIntegrationTests`, `QrPaymentWebTests` | sửa | Dùng provider test; bỏ test `simulate`; thêm test không có provider (503/404) và `/mock/confirm` đã bị gỡ |
| `compose.yaml`, `compose.local.yaml`, `.env.example`, `cloud.env.example` | sửa | Bỏ `PAYMENT_MOCK_ENABLED` |
| `scripts/e2e-smoke.mjs` | sửa | Bước FR-POS07–08 đổi từ QR giả lập sang thu tiền mặt 100.000 cho đơn 75.000 (kiểm tiền thừa 25.000) |
| `scripts/e2e_flow.py` | sửa | Mục 4 (QR) đổi sang tiền mặt, giữ nguyên các số phía sau (A còn 12, báo cáo 400.000 / 3 đơn): 4.1 bán A×1 tiền mặt, 4.2 thu tiền mặt lặp cùng khóa là idempotent, 4.3 hủy đơn giải phóng giữ hàng, 4.4 webhook trả 404 |
| `scripts/e2e.sh` | sửa | Bỏ `PAYMENT_MOCK_ENABLED` khỏi env của stack e2e |
| `README.md`, `docs/api-contracts.md`, `docs/decisions.md`, `docs/environment.md`, `docs/HUONG_DAN_DEPLOY_VERCEL.md` | sửa | Bỏ mô tả mock/QR giả lập; ghi quyết định D1 vào `decisions.md` |

## 2. Thay đổi hành vi / API

- POS chỉ có **Thu tiền mặt**. Không còn UI QR.
- Gỡ `POST /api/payments/{id}/mock/confirm|fail` (gọi có JWT trả 404).
- `POST /internal/qr-payments` → `503 QR_INTEGRATION_UNAVAILABLE` khi chưa có provider. Phía order-service, `POST /api/orders/{id}/payments/qr` vẫn tồn tại nhưng không còn lối vào từ UI; nếu gọi tay sẽ nhận lỗi 503 từ payment.
- `POST /api/payments/webhooks/{provider}` → `404 UNKNOWN_PROVIDER`.
- Backend QR (order `QrCheckout*`, scheduler, `PaymentProviderPort`, luồng webhook) **giữ nguyên** để gắn nhà cung cấp thật sau này: thêm một `@Component` cài `PaymentProviderPort` là chạy.
- Biến `PAYMENT_MOCK_ENABLED` không còn tác dụng. `.env.local-db` (file riêng, không track) vẫn còn dòng này, vô hại.

## 3. Kiểm chứng

| Lệnh | Kết quả |
|---|---|
| `web`: `npm run lint`, `npx tsc --noEmit`, `npx vitest run`, `npm run build` | PASS; vitest 9 file, 55 test |
| `payment-service`: `./mvnw -B -q clean test` với `PAYMENT_TEST_JDBC_URL` (PG 16 tạm, container `t02-pg` đã xóa) | **48 test, 0 lỗi, 0 skip** |
| `order-service`: `./mvnw -B -q clean test` với `SALES_TEST_JDBC_URL` (cùng PG tạm) | **95 test, 0 lỗi, 0 skip** |
| Stack local: rebuild `payment-service` + `web`, `up -d --wait` | 12 container healthy |
| `node scripts/e2e-smoke.mjs --env-file .env.local-db` | **PASS** (15 bước; bán tiền mặt → COMPLETED, trả hàng/hoàn tiền SUCCEEDED, báo cáo, kiểm kê) |
| `curl` qua gateway: webhook / `mock/confirm` không token | 404 / 401 |

Lưu ý khi build: phải `mvnw clean` (hoặc build Docker từ đầu). Build tăng dần của Maven giữ lại `MockVietQrProvider.class` cũ trong `target/` làm test sai (lần chạy đầu 2 test fail vì lý do này).

## 4. Ngoài phạm vi / rủi ro / việc cho task sau

- **Chưa chạy** `scripts/e2e.ps1` (`e2e_flow.py` dựng stack cô lập riêng). Đã kiểm cú pháp; để T06 chạy.
- **Chưa thao tác bằng trình duyệt**. Màn bán hàng được kiểm bằng test component và luồng API qua gateway.
- Comment trong `Refunds.java` / `JdbcRefundStore.java` vẫn nhắc "mock provider": vẫn đúng với payment QR cũ (provider `MOCK_VIETQR`) còn trong DB, hoàn tiền vẫn đồng bộ. Không sửa.
- `tailieu/` (báo cáo môn học) còn nhắc "QR mô phỏng" và `tailieu/build/demo_sales.mjs` gọi `mock/confirm`. Ngoài phạm vi, PM quyết định có cập nhật không.
- Stack local đang chạy (do T02 khởi động) để T04/T05 dùng tiếp.
