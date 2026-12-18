# 04 - Tài liệu: kết quả gộp

## Quyết định theo file
- `docs/BAO_CAO_KIEM_THU.md`: giữ nguyên HEAD (mục "Demo API bán hàng 14/12/2026"). Bỏ toàn bộ khối theirs (bổ sung 05/12 và 06/12: e2e 12/13 bước, seed-demo, test customer-service, Auth 34 test...) vì mô tả kết quả test của backend JPA đã bị bỏ, sẽ sai trên nhánh này. Không còn nội dung nào của theirs về rag law/web để giữ ở file này (chỉ nằm lẫn trong dòng e2e).
- `docs/environment.md`: giữ HEAD. Dòng theirs (1 câu về `up -d --force-recreate web` và `API_BASE_URL` khi dev) HEAD đã có tương đương. Các biến `LLM_*`, `KNOWLEDGE_DB_PASSWORD`, `KNOWLEDGE_DATABASE_*` đã có sẵn từ phần auto-merge (dòng 31, 42-45, 80) nên không cần thêm.
  - Còn sót (ngoài phạm vi): đoạn HEAD dòng ~99 vẫn nói job `neo4j-init`/`infra/neo4j/init.cypher`; compose*.yaml vẫn còn `SPRING_NEO4J_*`, `NEO4J_PASSWORD`. Cần agent infra dọn cho khớp pgvector.

## Hunk đã revert (file auto-merge)
- `docs/database.md`: bảng Sales trả về 5 bảng thường + 2 hạ tầng = 7 (theirs là 6/8, do `discount_policies`); tổng đổi 48/55 thành 47/54. Câu "Mỗi service dùng JPA `ddl-auto=validate`... bổ sung theo từng nhánh" thay bằng "Schema chỉ do bootstrap và migration tạo; service không tự tạo hoặc sửa bảng" (không khẳng định JPA).
- `README.md`: bỏ "chính sách giảm giá 20%" khỏi mô tả seed-demo và "giảm giá" khỏi mô tả luồng e2e.
- `docs/HUONG_DAN_TICH_HOP_CSDL.md`: các hunk chỉ bỏ Neo4j/Aura (khớp với việc chuyển sang pgvector), không giữ thông tin dropped: giữ nguyên.

## Giữ lại (theirs)
README: mô tả chín service, bảng cổng, mục `LLM_*`/legal-seed/`reingest`, `seed-demo.mjs`, `e2e-smoke.mjs`, tài khoản demo, `API_BASE_URL`. database.md: `knowledge_db` 5 bảng, `002_legal_graph`, pgvector/unaccent, bỏ Neo4j, bảng ánh xạ service-database.

## Cần xem lại thêm (README còn nghi ngờ)
- README mục `seed-demo`/`e2e-smoke` mô tả nhiều bước (PIN, khôi phục, trả hàng, QR giả lập, hạn mức theo chính sách...). Chúng phụ thuộc script khớp với backend OURS; nếu script gọi `/api/discounts` hoặc endpoint theirs-only thì README và script đều phải sửa.
- README dòng "Kịch bản không đi qua hồ sơ khách hàng ... xem traceability.md" và "Auth: PIN, khôi phục, hỗ trợ nhân viên" chưa kiểm chứng với backend ours.
- README "44 bảng nghiệp vụ" (theirs) so với database.md 47: chưa thống nhất.

## Danh sách không chính xác ở docs theirs (KHÔNG sửa)
- `docs/api-contracts.md`: toàn bộ file mô tả hợp đồng của backend JPA theirs. Đặc biệt: mục "Sales -> Customer" (`GET /internal/customers/{id}`; ours có wiring customer client nhưng hợp đồng cần đối chiếu), "Payment <-> Sales" (mục tiêu QR/hoàn tiền), "Sales/Payment -> Report" (sự kiện), "Web -> Inventory: kiểm kê" (ours có `004_stock_count_sessions`, cần đối chiếu API). Chỉ mục "Web -> KnowledgeGraph" (tra cứu luật, hỏi đáp luật) đúng cho nhánh này.
- `docs/decisions.md`: sai/không còn đúng ở dòng "Phạm vi giảm giá" (dùng `discount_policies`), "Quyền của Quản lý cửa hàng" (quyền thêm của 003_more_permissions), "Quản lý nhân sự trong hộ (RoleHierarchy)", "Trả hàng (FR-POS11)" (state machine REQUESTED/APPROVED/PROCESSING), "Nhận dữ liệu báo cáo" (Report/JdbcTemplate), "Hồ sơ khách hàng (customer-service không thêm migration)", "Dữ liệu demo và e2e (nhánh 21)", và mục "Nợ kỹ thuật đã biết" (nói về cài đặt theirs). Đúng cho nhánh này: "Kiến trúc" (9 service, 8 DB), "Kho văn bản luật và tra cứu" (pgvector, `002_legal_graph`).
- `docs/traceability.md`: sai cho các mục Xác thực và quản trị (test `authentication-service`, bước e2e), Danh mục sản phẩm và khách hàng (`CustomerApiIntegrationTest`), Kho, Bán hàng (đặc biệt "FR-POS05 Giảm giá" với `/api/discounts/policy`, tên FR-POS cũng lệch so với BAO_CAO ours: FR-POS05 là Gắn khách hàng), Báo cáo, cột E2E và "Phi chức năng". Chỉ mục "Trợ lý pháp luật (SRS 2.2.5)" dùng được.
- `docs/HUONG_DAN_DEPLOY_VERCEL.md`: chỉ nói về web (Vercel); không thấy nội dung backend. Cần xác nhận `API_BASE_URL` trỏ tới Gateway và các màn hình web không dựa vào endpoint theirs-only (ví dụ `/api/discounts`).

Kiểm tra: không còn `<<<<<<<`, `=======`, `>>>>>>>` trong các file đã chạm (`BAO_CAO_KIEM_THU.md`, `environment.md`, `README.md`, `database.md`, `HUONG_DAN_TICH_HOP_CSDL.md`).
