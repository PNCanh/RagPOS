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
- Khi có backend công khai, thêm vào *Settings → Environment Variables* các biến mà `web/proxy.ts` đọc: `AUTH_SERVICE_URL`, `PRODUCT_SERVICE_URL`, `INVENTORY_SERVICE_URL`, `ORDER_SERVICE_URL` (cũng phục vụ `/api/returns`), `RAG_SERVICE_URL`, `REPORT_SERVICE_URL`, `CUSTOMER_SERVICE_URL` (URL gốc, không có `/api`), rồi *Redeploy*. `API_BASE_URL` không được proxy đọc; proxy không có route `/api/payments`. Cookie phiên HttpOnly cần cùng origin nên mọi gọi API đi qua `/api/*` của web.
- Node runtime: Vercel dùng Node 22 theo `package.json`/mặc định; `output: "standalone"` trong `next.config.ts` không ảnh hưởng Vercel.

## Kiểm tra sau deploy

- `/login` hiện màn đăng nhập; bấm "Xem thử giao diện với dữ liệu mẫu" → `/demo` → chọn vai trò → `/overview`.
- Nếu `/` hiện "RagPOS service status" nghĩa là `APP_ENV=test`: sửa biến môi trường rồi Redeploy.
