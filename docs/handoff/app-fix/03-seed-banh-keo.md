# Handoff 03 (T03): Seed 10 loại bánh kẹo

- **Trạng thái:** DONE · 2026-12-21 · nhánh `fix/app-real-data` · commit: xem `git log -- scripts/seed-demo.mjs`. Sandbox của Codex chặn `git add` (không tạo được `index.lock` của worktree) nên Codex không tự commit; Claude chép 2 file từ worktree sang nhánh chính và commit.
- **Người thực hiện:** Codex gpt-6.2-astra · effort low
- **Reviewer:** Claude Opus 5.5. Đã review diff và đồng ý đổi khóa idempotency danh mục từ vị trí sang tên (tránh trùng khóa vị trí 0 với "Đồ uống" cũ). Đã chạy lại `node --check` (PASS) và grep SKU cũ: chỉ còn "Đồ uống" trong `e2e-smoke.mjs`, nơi tự tạo dữ liệu riêng nên không bị ảnh hưởng.
- **Sandbox Codex:** ĐÃ XÓA. Đã chạy `git worktree remove --force ../RagPOS-codex-T03`, `git branch -D codex/T03` và `git worktree prune`. Codex không tạo thư mục tạm nào trong `%TEMP%` (đã kiểm tra).

## 1. File thay đổi

| File | Loại | Ghi chú |
| --- | --- | --- |
| `scripts/seed-demo.mjs` | Sửa | Thay danh mục, 10 dòng sản phẩm và chú thích về số lượng. |
| `docs/handoff/app-fix/03-seed-banh-keo.md` | Thêm | Ghi kết quả kiểm chứng T03. |

## 2. Thay đổi hành vi / API

Trên dữ liệu mới, seed tạo một danh mục Bánh kẹo với 10 SKU từ BK-001 đến BK-010. Mỗi sản phẩm có mã EAN-13 mẫu đầu 893, giá bán theo quy cách đóng gói, tồn đầu kỳ và ngưỡng cảnh báo. Khóa chống tạo trùng danh mục dùng tên đã mã hóa để tránh trùng khóa vị trí 0 của danh mục Đồ uống cũ. API giữ nguyên.

## 3. Kiểm chứng

- `node --check scripts/seed-demo.mjs` kết thúc với mã 0, không có đầu ra.
- `node -` chạy đoạn kiểm tra độc lập trên mảng PRODUCTS trích từ file, không import mô-đun. Kết quả: `PASS: 10 rows, BK-001..BK-010, 10 unique valid 893 EAN-13 barcodes`.

## 4. Ngoài phạm vi / rủi ro / việc cho task sau

Theo phạm vi T03, chưa chạy stack hoặc seed hai lần để kiểm chứng trên DB. Nếu DB từng chạy seed cũ, script giữ sản phẩm và danh mục đã có, bỏ qua bước tạo sản phẩm khi trùng SKU nhưng vẫn đối chiếu ngưỡng tồn theo SKU. Dùng DB mới khi kiểm tra danh mục mẫu gồm đúng 10 sản phẩm.
