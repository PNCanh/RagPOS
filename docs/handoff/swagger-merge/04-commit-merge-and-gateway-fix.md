# Handoff 04: Commit merge và sửa StripPrefix của gateway

- **Trạng thái:** XONG
- **Người thực hiện:** Claude Opus (điều phối)
- **Ngày:** 2026-12-16

## Đã làm
1. Commit merge swagger: `7a27862` (local, chưa push). PM đã duyệt qua yêu cầu "làm theo 00-SUMMARY".
2. `6cf9cc3 fix(gateway)`: bỏ `StripPrefix=2` khỏi route `/api/inventory/**`.
   - Lý do: mọi controller inventory đều map `/api/inventory/...`, nên khi strip thì request qua gateway bị 404.
   - Web (`web/proxy.ts`) gọi thẳng inventory, không qua gateway, nên không bị ảnh hưởng.
   - Test gateway: PASS.

## Quyết định của PM cho phần tiếp theo (2026-12-16)
- Thêm Swagger cho product-service và payment-service. Giữ nguyên mặc định `SWAGGER_ENABLED`.
- Đổi cổng mặc định của payment-service từ 8086 sang **8088**. Product giữ 8086.
- Port `ragpos-common` và `customer-service` từ `af5194d`, **chỉ dùng helper cho code mới**, không refactor code hiện có.
- Phạm vi vòng nghiệp vụ: **đủ như af5194d** (customer, giữ hàng, VietQR/webhook, refund, trả hàng, phiếu nhận hàng trả lại, report ingest, đối soát, export).

## Đang chạy
- T05 (Codex, medium): Swagger cho product và payment, đổi cổng payment sang 8088.
- T06 (Claude Opus, Plan agent): thiết kế hợp đồng cho vòng nghiệp vụ và chia task, ghi vào `06-design-service-loop.md`.
