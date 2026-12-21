# Deploy web lên Vercel

Chỉ deploy phần `web/` (Next.js). Backend Spring Boot không chạy trên Vercel. Nếu không trỏ web tới backend công khai, các route `/api/*` rewrite của `web/proxy.ts` tới `127.0.0.1` nên không hoạt động; chỉ màn demo `/demo` dùng dữ liệu mẫu trong trình duyệt. Backend chạy bằng Docker theo [environment.md](environment.md).

## Lần đầu

1. Vào <https://vercel.com/new>, đăng nhập bằng GitHub, cho Vercel quyền đọc repo `luongng527/RagPOS` (có thể chọn chỉ repo này).
2. Bấm **Import** cạnh `RagPOS`.
3. Trong màn cấu hình:
   - **Root Directory**: bấm *Edit*, chọn `web`.
   - **Framework Preset**: Next.js (tự nhận).
   - **Build Command / Output Directory**: để mặc định.
   - **Environment Variables**: thêm `APP_ENV` = `local` (không bắt buộc, chỉ để rõ ràng; `test` sẽ hiện bảng trạng thái dịch vụ thay vì màn đăng nhập).
4. Bấm **Deploy**. Build mất khoảng 1–2 phút; xong có URL dạng `https://ragpos-<tên>.vercel.app`.

## Sau đó

- Mỗi lần push lên `main` Vercel tự build lại production. Mỗi nhánh khác được một URL preview riêng (xem trong tab *Deployments*).
- Đổi nhánh production: *Settings → Git → Production Branch*.
- Khi có backend công khai, thêm vào *Settings → Environment Variables* **1 biến duy nhất** `API_GATEWAY_URL` (URL gốc của `api-gateway`, không có `/api`), rồi *Redeploy*. Đồng thời **bắt buộc** thêm domain Vercel (ví dụ `https://ragpos-<tên>.vercel.app`) vào `CORS_ALLOWED_ORIGINS` của `api-gateway` để các request ghi có cookie vượt qua kiểm tra CORS/CSRF (`CsrfOriginGuardFilter`). Cookie phiên HttpOnly cần cùng origin nên mọi gọi API đi qua `/api/*` của web (không proxy `/api/payments`, trừ `POST /api/payments/:id/mock/confirm` khi `PAYMENT_MOCK_ENABLED=true`).
- Node runtime: Vercel dùng Node 22 theo `package.json`/mặc định; `output: "standalone"` trong `next.config.ts` không ảnh hưởng Vercel.

## Kiểm tra sau deploy

- `/login` hiện màn đăng nhập; bấm "Xem thử giao diện với dữ liệu mẫu" → `/demo` → chọn vai trò → `/overview`.
- Nếu `/` hiện "RagPOS service status" nghĩa là `APP_ENV=test`: sửa biến môi trường rồi Redeploy.
