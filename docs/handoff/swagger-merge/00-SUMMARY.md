# Tổng kết: Merge Swagger/OpenAPI vào `merge/conflict-pr11-pr15`

**Trạng thái:** đã merge và stage, test PASS, **CHƯA COMMIT, chờ PM duyệt**.

## Phân công
| Task | Thực hiện | Model / effort | Lý do chọn |
|---|---|---|---|
| 01 Merge và giải quyết conflict | Claude (điều phối) | Opus, cao | Quyết định cấu hình quan trọng, cần quyền cao nhất |
| 02 Build và test 8 module | Codex | gpt-6.2-astra, medium | Việc cơ học, chỉ đọc mã |
| 03 Review bảo mật và độ phủ | Claude subagent | Sonnet, medium | Review có chiều sâu nhưng phạm vi hẹp |

## Kết quả
- Có 3 conflict, cả ba đều giữ cả hai phía (xem [01](01-merge-and-conflicts.md)). Không có logic business nào bị thay đổi.
- Test 8/8 module PASS (xem [02](02-build-and-test.md)).
- Không có vấn đề critical (xem [03](03-review-security-coverage.md)).

## Cần PM duyệt
1. **Commit merge** (chỉ ở local, chưa push).
2. **Out-of-scope:** có thêm Swagger cho `product-service` và `payment-service` không? Nếu thêm thì cần chốt cổng 8086, đang bị dùng trùng.
3. **Out-of-scope, sẵn có trên main:** gateway dùng `StripPrefix=2` trong khi controller inventory map `/api/inventory/...`, nên request qua gateway có thể 404.
4. **Tùy chọn:** đổi `SWAGGER_ENABLED` mặc định trong yaml của các service sang `false`.

## Ghi chú
- `stash@{0}` (temp, của `test/merge-swagger-openapi-main`) không bị động tới.
- Thư mục `docs/handoff/` chưa được track. Chưa đưa vào commit merge.
