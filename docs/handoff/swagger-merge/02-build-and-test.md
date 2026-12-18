# Handoff 02: Build và test sau merge

- **Trạng thái:** XONG, tất cả PASS
- **Người thực hiện:** Codex (`gpt-6.2-astra`, effort medium, sandbox workspace-write, chỉ đọc mã nguồn). Claude Opus tự chạy lại gateway và `InventoryOpenApiTests` để kiểm chứng.
- **Ngày:** 2026-12-16

| Module | Kết quả | Ghi chú |
|---|---|---|
| api-gateway | PASS | 4 passed (Claude chạy lại: PASS) |
| authentication-service | PASS | 52 passed |
| inventory-service | PASS | 40 passed, 22 skipped (Claude chạy lại `InventoryOpenApiTests`: PASS) |
| order-service | PASS | 13 passed, 28 skipped |
| rag-service | PASS | 12 passed |
| report-service | PASS | 8 passed |
| product-service | PASS | 49 passed, 11 skipped |
| payment-service | PASS | 1 passed, 8 skipped |

## Blocker môi trường (không do merge)
- 69 integration test bị skip vì chưa set `INVENTORY_TEST_JDBC_URL`, `SALES_TEST_JDBC_URL`, `PRODUCT_TEST_JDBC_URL`, `PAYMENT_TEST_JDBC_URL`. Muốn chạy đủ thì cần một Postgres thật.
- Trong sandbox của Codex, `C:\.m2\repository` không ghi được nên Codex dùng cache tạm. Không ảnh hưởng tới kết quả.

## MINOR, có sẵn trên main
- `CountSessionExpiryScheduler` chạy trong profile `test` (H2), nơi không có bảng `stock_count_sessions`, nên log ra `BadSqlGrammarException` nhưng test vẫn pass. `InventoryServiceApplicationTests` của main cũng gặp lỗi này. Chưa sửa, để giữ nguyên logic.
