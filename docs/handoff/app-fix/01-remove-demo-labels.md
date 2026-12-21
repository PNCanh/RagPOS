# Handoff 01 (T01): Bỏ label mô phỏng và giả lập

- **Trạng thái:** DONE · 2026-12-21 · nhánh `fix/app-real-data` · commit `chưa commit (điều phối viên sẽ commit)`
- **Người thực hiện:** Claude Sonnet 5.5 · effort medium
- **Reviewer:** Claude Opus 5.5 (đã review diff; tự chạy lại lint, vitest 56/56, build: PASS). Bổ sung khi review: gỡ hai ô "Doanh thu bán sỉ/lẻ" (tỷ lệ 56/44 giả, backend không có khái niệm sỉ/lẻ) khỏi `overview/screen.tsx`.
- **Sandbox Codex:** không áp dụng

## 1. File thay đổi
| File | Loại | Ghi chú |
|---|---|---|
| `web/app/layout.tsx` | sửa | Gỡ `DemoProvider` |
| `web/app/demo/page.tsx` | xóa | Trang `/demo` |
| `web/features/demo/data.ts`, `provider.tsx` | xóa | Không còn nơi nào import |
| `web/features/session/provider.tsx` | sửa | Bỏ prefix `/demo` và kiểm tra pathname `/demo` |
| `web/app/globals.css` | sửa | Xóa `.demo-grid` (kể cả trong media query) |
| `web/features/returns/screen.tsx` | sửa | "tiền mặt hoặc QR mô phỏng" thành "bằng tiền mặt" |
| `web/features/overview/screen.tsx` | sửa | Bỏ `useDemo`/`DEMO_TODAY`; dữ liệu rỗng + `EmptyState`; bỏ nhãn "minh họa", "số liệu mẫu" |
| `web/features/reports/report-data.ts` | sửa | Bỏ fixture; `collectReport()` trả rỗng; `getPeriod` dùng ngày thực |

## 2. Thay đổi hành vi
- Tổng quan hiện 0 và "Chưa có dữ liệu" cho hóa đơn và tồn kho; ngày mặc định là ngày hiện tại.
- `/demo` không còn (404). Không có chỗ nào dùng `useDemo().notify`; màn hình khác đã dùng `useSession().notify`.
- `.mock-box` và phần QR trong sales giữ nguyên (T02).

## 3. Kiểm chứng (từ `web/`)
- `npm run lint`: PASS, không cảnh báo.
- Repo không có script `test`; chạy `npx vitest run`: 9 file, 56 test PASS. Không test nào dùng fixture demo hay route `/demo`.
- `npm run build`: PASS. Lần đầu lỗi type do `.next/dev/types` cũ còn tham chiếu `app/demo`; đã xóa thư mục cache (đã gitignore) rồi build lại.
- `grep -rniE "mô phỏng|giả lập|demo" web/app web/features web/components`: còn 3 dòng, đều ở `web/features/sales/screen.tsx` (167, 171, 182, QR mô phỏng) thuộc T02.

## 4. Ngoài phạm vi / việc cho task sau
- T02: gỡ QR mô phỏng trong sales, `pos.simulate`, `.mock-box`, test `pos-flow.test.tsx` (dòng 70, 84 dùng "Tạo mã QR mô phỏng").
- T05: nối Tổng quan (`overview/screen.tsx`, `report-data.ts`) vào report/order/inventory API; màn Báo cáo (`reports/`) không import `report-data` nên chưa động tới. `report-data.ts` giờ là stub có `TODO(T05)`. Hai ô "Doanh thu bán sỉ/lẻ" (tỷ lệ 56/44 giả) đã được reviewer gỡ.
