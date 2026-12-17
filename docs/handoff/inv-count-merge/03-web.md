# 03 - Web (Next.js) sau merge feat/inv-count-adjust

## Trạng thái
- 6 file xung đột đã chọn OURS (`git checkout --ours`): `app/(workspace)/inventory/page.tsx`, `features/inventory/api.ts`, `features/inventory/screen.tsx`, `features/products/api.ts`, `package-lock.json`, `proxy.ts`. Không còn marker conflict trong `web/`.
- `npm run lint`: sạch. `npx tsc --noEmit`: sạch. `npm run build`: thành công (26 route, có `/customers`, `/products`, `/returns`, `/reports`, `/law`, `/staff/audit`...). Chưa commit, chưa chạy `git add`.
- Chưa chạy vitest (không có script `test`; thư mục `tests/` của ours giữ nguyên).

## Dependency
- Theirs thêm: `qrcode ^1.5.4`, `@types/qrcode ^1.5.6` (dùng ở `features/sales/checkout.tsx`).
- Theirs xóa `write-excel-file` (và hàm `downloadExcel` trong `lib/format.ts`) -> tôi KHÔNG nhận phần xóa này, vì ours `features/products/product-tab.tsx` vẫn gọi `downloadExcel`. Giữ `write-excel-file 4.1.1`.
- `package-lock.json` tạo lại bằng `npm install` từ lockfile ours (+ qrcode). 17 cảnh báo `npm audit` có sẵn, không xử lý.

## Thay đổi ngoài việc chọn ours (mỗi dòng đều có lý do)
| File | Thay đổi | Lý do |
|---|---|---|
| `web/features/products/api.ts` | THÊM cuối file `productApi` (categories, createCategory, updateCategory, search, byIds, get, create, update) dùng `lib/api.ts` | `features/products/screen.tsx`, `use-product-names.ts`, `features/sales/screen.tsx` import `productApi`. Không đụng code ours. |
| `web/features/inventory/api.ts` | THÊM `inventoryApi` (createReturnReceipt, confirmReturnReceipt) | `features/returns/screen.tsx` import. |
| `web/lib/format.ts` | Khôi phục `downloadExcel` (= bản HEAD) | ours `product-tab.tsx` cần. Theirs chỉ xóa hàm này, không thêm gì. |
| `web/package.json` | Giữ `write-excel-file` (xem trên) | như trên |
| `web/proxy.ts` | THÊM rewrite cho `/api/orders|returns` (8083), `/api/law` (8084), `/api/reports` (8085), `/api/customers` (8087), `/api/payments` (8088) + matcher; env `ORDER_SERVICE_URL`, `RAG_SERVICE_URL`, `REPORT_SERVICE_URL`, `CUSTOMER_SERVICE_URL`, `PAYMENT_SERVICE_URL` | proxy ours chỉ route auth/products/categories/inventory; các màn mới của theirs sẽ 404 nếu không có. Chỉ thêm, không sửa nhánh cũ. Cần infra truyền các env này cho container web (compose). |

## Contract (web sau merge so với backend OURS)
Quy ước: OK = path + method + field chính khớp; field = path đúng nhưng thân/phản hồi lệch; path = sai đường dẫn/method; missing = backend không có endpoint. Chỉ rà field cho các luồng chính, phần còn lại ghi "path OK".

### Auth (`features/auth/screens.tsx`, `features/session/provider.tsx`, `lib/api.ts`, `lib/auth-session.ts`)
| Gọi | Backend | Trạng thái |
|---|---|---|
| POST /api/auth/login, /register, /logout, /refresh, GET /me, POST /pin/setup, /login/pin, /password/forgot, /password/reset, /password/change | AuthController | OK (path) |

### Quản trị / nhân sự (`features/management/api.ts`)
| Gọi | Backend | Trạng thái |
|---|---|---|
| GET /api/auth/staff, POST /api/auth/staff, POST /{id}/lock, /disable, /unlock, /reset-pin, /reset-password, PUT /{id}/permissions | StaffManagement/Support | OK (path) |
| PUT /api/auth/staff/{id} (updateStaff) | PATCH /{userId} | path mismatch (method) |
| GET /api/auth/staff/{id} (getStaff) | chỉ có GET /{id}/permissions | missing endpoint |
| GET /api/auth/staff/permission-catalog | không có | missing endpoint |
| GET /api/auth/admin/tenants, POST .../approve, /lock, /unlock | SystemAdminController | OK (path) |
| POST /api/auth/admin/tenants/{id}/extend | chỉ có PATCH /tenants/{id} | missing endpoint |
| GET/PUT /api/auth/admin/policies | /api/auth/admin/security-policies | path mismatch |
| GET /api/auth/audit | /api/auth/admin/audit-logs (tham số: tenantId, actorUserId, action, result, from, to, page, size) | path mismatch |

### Sản phẩm / danh mục (`features/products/screen.tsx`, `use-product-names.ts`, sales picker)
| Gọi | Backend | Trạng thái |
|---|---|---|
| GET /api/products (q, categoryId, status, page, size) | ProductController | OK |
| GET /api/products?ids=a,b | không có tham số `ids` (bị bỏ qua, trả trang đầu) | field mismatch (`byIds` trả sai dữ liệu) |
| POST /api/products | thân ours: productName, sku, barcode, unitCode, sellingPrice, categoryId, initialQuantity (không có quantityScale, currency; cần Idempotency-Key) | field mismatch (thiếu idempotency, thừa quantityScale) |
| PUT /api/products/{id} | ours cần expectedVersion; web theirs không gửi, và gửi `status` | field mismatch |
| GET /api/products/{id} | trả `ProductDetailView` (có `.product`) trong khi types/product.ts kỳ vọng Product phẳng | field mismatch |
| GET /api/categories, POST /api/categories | CategoryController | OK (path); POST cần Idempotency-Key |
| PUT /api/categories/{id} (đổi tên/status) | PATCH /{id} + POST /{id}/activate|deactivate | path mismatch |

### Kho (`features/returns/screen.tsx`)
| Gọi | Backend | Trạng thái |
|---|---|---|
| POST /api/inventory/return-receipts (returnId, items[{returnItemId, sellableQuantity, damagedQuantity, conditionNote}], note) | ReturnReceiptController.create: cần header Idempotency-Key; thân `ReceiveRequest` | field mismatch (web không gửi Idempotency-Key; cần đối chiếu `ReceiveRequest`) |
| POST /api/inventory/return-receipts/{id}/confirm | không có (ours nhận hàng 1 bước, tạo là ghi RETURN_IN) | missing endpoint |
| GET /api/inventory/return-receipts | có (trả List, không phải PageResult) | field mismatch |
Ghi chú: các call kho của ours (`features/inventory/*`, `count-api.ts`) dùng `apiFetch` và khớp backend ours.

### Bán hàng (`features/sales/api.ts`) - order-service ours
| Gọi | Backend | Trạng thái |
|---|---|---|
| POST /api/orders | trả `{orderId, orderNumber, createdBy, createdAt}` (không phải Order đầy đủ) | field mismatch |
| GET /api/orders (from,to,status,createdBy,q,productId) | tham số ours: orderNumber,status,createdFrom,createdTo,page,size; trả `{items,page,size,hasNext}` (không có totalElements) | field mismatch |
| GET /api/orders/{id} | `FindOrder.Result` (items: productId,name,unit,... không có orderItemId; không có paymentId, customerId) | field mismatch |
| GET /api/orders/{id}/detail | không có (có /history, /receipt) | missing endpoint |
| POST /api/orders/{id}/cancel | có, trả 204 (web mong Order) | field mismatch |
| POST /api/orders/{id}/items | có, cùng thân `{productId, quantity}` | OK (path); phản hồi lệch |
| PUT /api/orders/{id}/items/{orderItemId} (quantity) | PATCH /items/{productId} | path mismatch (method + khóa là productId) |
| DELETE /api/orders/{id}/items/{orderItemId} | DELETE /items/{productId} | path mismatch (khóa) |
| PUT /api/orders/{id}/discount {type,value} | PUT /items/{productId}/discount {amount} (giảm theo dòng) | missing endpoint |
| POST /api/orders/{id}/confirm {expectedTotal} | có, trả 204, không nhận expectedTotal | field mismatch |
| POST /api/orders/{id}/reopen | không có | missing endpoint |
| PUT /api/orders/{id}/customer {customerId} | OrderCustomerController | OK (path) |
| POST /api/orders/{id}/payments {method,cashReceived} | POST /payments/cash (204), POST /payments/qr (201, QrPaymentResponse) | path mismatch |
| GET /api/orders/{id}/payment-status | QrCheckoutController | OK (path); phản hồi `QrStatus` khác `Checkout{order,payment}` |
| POST /api/payments/{id}/mock/confirm, /mock/fail | QrPaymentController | OK (path) |
| GET/PUT /api/discounts/policy | không có service nào | missing endpoint |

### Trả hàng (`features/returns/api.ts`)
| Gọi | Backend | Trạng thái |
|---|---|---|
| POST /api/returns {orderId,reason,items[{orderItemId,quantity}]} | ReturnController (`@JsonAlias("items")`) | OK |
| GET /api/returns, GET /{id}, POST /{id}/approve {items,note}, POST /{id}/reject {reason} | ReturnController; `ReturnView` khớp `types/return.ts` | OK |

### Khách hàng (`features/customers/api.ts`)
| GET/POST/PUT /api/customers, GET /{id} | CustomerController; thân và `CustomerView` khớp types/customer.ts; trả PageResult | OK |

### Báo cáo (`features/reports/api.ts`)
| Gọi | Backend | Trạng thái |
|---|---|---|
| GET /revenue, GET /products, POST /snapshots, POST /exports, GET /exports/{id}/file | ReportController | OK (path); chưa đối chiếu từng field của RevenueReport/ReportSnapshot |

### Luật (`features/law/api.ts`)
| GET /documents, /documents/{id}, /nodes/{id}, /search, GET/POST /conversations, GET /conversations/{id}, POST /{id}/messages | LawController, LawAssistantController | OK (path); field chưa đối chiếu sâu |

### Gateway / proxy
- Gateway có route cho auth, inventory, order (`/api/orders`, `/api/returns`), customer, product, payment, report, rag. Không có route `/api/discounts` -> màn chiết khấu theirs 404.
- `web/proxy.ts` (ours) không còn chặn đăng nhập (bản theirs có redirect `/login` khi thiếu cookie) và không dùng `API_BASE_URL`; đã thêm rewrite theo service như bảng trên.

### Scripts (đọc, không sửa) - dựa trên API kiểu theirs nên lệch backend ours
| Gọi trong `scripts/` | Backend ours | Trạng thái |
|---|---|---|
| auth: login, register, staff, password/change, pin/setup, login/pin, pos/staff, admin/tenants (+approve), me, lock | AuthController, Staff, SystemAdmin | OK |
| categories, products (q, size), customers (phone, q) | product/customer service | OK (path); products thiếu Idempotency-Key và có `quantityScale`, `currency` |
| POST /api/inventory/stock-in, /stock-out | /api/inventory/vouchers/stock-in, /stock-out | path mismatch |
| PUT /api/inventory/balances/{id}/minimum | PUT /balances/{id}/threshold | path mismatch |
| GET /api/inventory/transactions | /api/inventory/ledger/stock | path mismatch |
| GET /api/inventory/balances?lowStock=true | tham số `underThreshold` | field mismatch |
| POST /api/inventory/counts (+ countId) , POST /adjustments (tạo yêu cầu) | counts là phiên: /counts/sessions...; adjustments không có POST tạo | missing endpoint |
| POST /adjustments/{id}/approve, /reject | có | OK |
| PUT /api/discounts/policy | không có | missing endpoint |
| POST /api/orders (Idempotency-Key), PUT /customer, POST /items, GET /{id} | có (phản hồi lệch) | OK (path) |
| PUT /api/orders/{id}/discount, POST /payments, POST /reopen, GET /detail | không khớp (xem bảng bán hàng) | path mismatch / missing |
| POST /api/orders/{id}/confirm, /cancel | có (204, không expectedTotal) | field mismatch |
| GET /payment-status, POST /api/payments/{id}/mock/confirm | có | OK |
| GET /api/reports/revenue | có | OK |
| POST /api/returns, /approve, GET /{id} | có | OK |
| POST /api/inventory/return-receipts + /confirm | create có (cần Idempotency-Key), confirm không có | missing endpoint |
| GET /api/law/search, POST/GET /api/law/conversations, POST /messages | có | OK |
`scripts/lib/ragpos-client.mjs` là client chung (cookie + header), không có endpoint riêng.

## Orphan (không import được từ route nào sau merge)
- `web/features/products/use-product-names.ts` (theirs, mới): không ai import.
- `web/features/invoices/screens.tsx` (ours, có sẵn): bị `app/(workspace)/invoices/page.tsx` của theirs chuyển sang `features/invoices/history.tsx`, nay mồ côi.
- Trùng chức năng cần PM chốt: `/products` (theirs, `features/products/screen.tsx`, dùng API kiểu theirs) và tab sản phẩm trong `/inventory` (ours, `product-tab.tsx`); cả hai cùng tồn tại.
- Lưu ý: `app/error.tsx`, `app/not-found.tsx`, `tests/**` không phải orphan (convention của Next/vitest). `types/ragpos.ts` bị theirs xóa; không còn ai dùng, build sạch.

## Câu hỏi cho PM
1. Các màn theirs (sales checkout, hóa đơn, trả hàng nhận kho, chiết khấu, quản trị nhân sự/tenant/policy/audit, sản phẩm mới) gọi API kiểu cũ của theirs, lệch nhiều với backend ours (bảng trên). Hướng xử lý: (a) chỉnh web theirs theo API ours, (b) thêm adapter/endpoint phía backend, hay (c) tạm ẩn các màn lệch khỏi menu?
2. `/products` mới và tab sản phẩm của `/inventory` trùng nhau: giữ một?
3. `scripts/seed-demo.mjs` và `scripts/e2e-smoke.mjs` viết theo API theirs; sửa script theo ours hay giữ?
4. Cần mang lại guard đăng nhập của `proxy.ts` theirs (redirect `/login`) không? Hiện ours không có.
5. Chấp nhận việc em thêm rewrite các service vào `proxy.ts` ours (chỉ thêm), và infra cần truyền env `*_SERVICE_URL` cho container web?

---

# Vòng 2 - áp dụng chặt "giữ web hiện tại, chỉ thêm màn có contract khớp"

**Lưu ý:** các bảng ở phía trên là kết quả vòng 1. Với các màn đã bị revert/xóa ở vòng 2 thì mục lệch contract trong đó không còn áp dụng (chỉ còn giá trị lịch sử).

## Giữ nguyên bản theirs
- Màn: returns (`features/returns/*`), reports (`features/reports/*`), law (`features/law/*`), customers (`app/(workspace)/customers` + `features/customers/{api,screen}.tsx`).
- Hạ tầng dùng chung: `lib/api.ts`, `types/{auth,customer,inventory,law,order,report,return}.ts`, `features/session/provider.tsx`, `features/auth/screens.tsx`, `components/{app-shell,ui}.tsx`, `app/layout.tsx` (SessionProvider + DemoProvider), `design-system/`.
- `components/access.tsx`: giữ bản theirs (permission theo session) và THÊM nhận `roles` kiểu demo (`owner|manager|cashier|stock|admin`), ánh xạ từ role thật (OWNER->owner, SALES_STAFF->cashier, WAREHOUSE_STAFF->stock, SYSTEM_ADMIN->admin) để các trang ours đã revert vẫn biên dịch và gate đúng.
- `components/app-shell.tsx`: bỏ mục điều hướng `/products` (route đã xóa).

## Revert về HEAD (ghi lại nội dung `git show HEAD:...`, không đụng index)
`features/sales/screen.tsx`, `features/management/screens.tsx`, `features/products/api.ts`, `app/(workspace)/{invoices/page.tsx, invoices/[id]/page.tsx, staff/page.tsx, staff/support/page.tsx, admin/page.tsx, stores/page.tsx, account/page.tsx, account/change-password/page.tsx, sales/page.tsx}`.
Kéo theo (vì các màn ours trên cần kiểu/state demo cũ): `types/ragpos.ts`, `features/demo/data.ts`, `features/demo/provider.tsx` cũng về HEAD. `lib/format.ts` giờ trùng HEAD (không còn khác biệt).

## Xóa (file theirs mới, không còn importer)
`app/(workspace)/products/`, `app/(workspace)/staff/audit/`, `features/products/screen.tsx`, `features/products/use-product-names.ts`, `features/sales/checkout.tsx`, `features/invoices/history.tsx`, `features/management/api.ts`, `features/customers/picker.tsx`, `types/product.ts`, `types/payment.ts`.

## Giữ lại vì còn dùng, đã thu gọn
- `features/sales/api.ts`: returns screen cần `orderApi.list`; đã rút còn đúng hàm này (bỏ createDraft, confirm, payments, discount, mock...).
- `features/inventory/api.ts`: giữ phần thêm `inventoryApi` (createReturnReceipt, confirmReturnReceipt) cho returns.
- `features/products/api.ts`: về HEAD (không còn ai cần `productApi`).

## Dependency / proxy
- Bỏ `qrcode` và `@types/qrcode` khỏi `package.json` và lockfile (`npm install`, gỡ 25 gói). Giữ `write-excel-file`.
- `proxy.ts`: giữ rewrite cho `/api/orders|returns` (8083), `/api/law` (8084), `/api/reports` (8085), `/api/customers` (8087); bỏ `/api/payments`.

## Kết quả kiểm tra
- `npx tsc --noEmit`: sạch. `npm run lint`: sạch. `npm run build`: thành công, 24 route: `/`, `/account`, `/account/change-password`, `/admin`, `/customers`, `/demo`, `/forgot-password`, `/inventory`, `/invoices`, `/invoices/[id]`, `/law`, `/login`, `/overview`, `/pin`, `/register`, `/reports`, `/reset-password`, `/returns`, `/sales`, `/setup-pin`, `/staff`, `/staff/support`, `/stores` (+ `/_not-found`). Không còn `/products`, `/staff/audit`.
- Không còn marker conflict trong `web/`. Orphan còn lại: không có (ngoài `app/error|not-found`, `tests/**`, config).

## Lệch contract còn lại trong các màn đã giữ
- Returns - tìm đơn: `orderApi.list({q,size})` gọi `GET /api/orders?q=...`; backend ours lọc theo `orderNumber` (không có `q`), trả `{items,page,size,hasNext}` với `Summary` (không có `items` dòng hàng, `orderItemId`, `customerId`...) và không có `totalElements`. Màn chọn đơn để trả hàng có thể không tìm được hoặc thiếu dòng hàng (field mismatch).
- Returns - nhận hàng: `POST /api/inventory/return-receipts` thiếu header `Idempotency-Key` (backend yêu cầu) và `POST .../{id}/confirm` không tồn tại (missing endpoint) -> bước nhận hàng sẽ lỗi. `GET /return-receipts` trả List thay vì PageResult.
- Returns (tạo/duyệt/từ chối/xem) khớp. Customers khớp. Reports/law khớp path; field chưa rà sâu.
- Các màn ours đã revert (sales, invoices, staff, admin, stores, account) vẫn chạy trên dữ liệu demo (`useDemo`), không gọi API thật của order/payment/auth-staff, nên không có lệch contract mới; `features/auth/screens.tsx` (theirs) vẫn gọi các endpoint auth đã OK ở bảng vòng 1.
- Gate quyền: các màn demo chỉ cho role map từ session; `overview/reports/returns/law/customers` dùng `permissions` theo backend.
- `scripts/seed-demo.mjs`, `scripts/e2e-smoke.mjs` không đổi: vẫn lệch như bảng vòng 1 (đổi tên endpoint kho, discounts, payments, reopen...).
