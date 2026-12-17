# Tổng kết: Merge `feat/inv-count-adjust` (af5194d) vào `merge/conflict-pr11-pr15`

**Trạng thái:** ĐÃ COMMIT theo duyệt của PM (chỉ ở local, chưa push). Merge: `da5c844` (parent `6b0dbc6`, `af5194d`). Sửa sau merge: `c956b65`.

- Merge đang **stage ngay trên nhánh `merge/conflict-pr11-pr15`** (thư mục chính). HEAD là `6b0dbc6`, MERGE_HEAD là `af5194d`, cây index là `ee8d4c3`.
- Quá trình thực hiện:
    - Lần merge thử ở thư mục chính bị lỗi giữa chừng do có file bị khóa (`unable to unlink ... Invalid argument`). Index không bị đổi, và các file dở dang đã được dọn sạch.
    - Merge và giải quyết conflict được làm trong worktree tạm `RagPOS-merge-inv` (nhánh `merge/inv-count-adjust`).
    - Kết quả được đưa về thư mục chính bằng `git merge --no-commit --no-ff -s ours feat/inv-count-adjust` (chỉ để tạo MERGE_HEAD), sau đó `git read-tree -m -u HEAD ee8d4c3`. Cách này chỉ ghi các file khác HEAD, nên không đụng tới các file đang bị khóa ở backend.
    - Worktree tạm đã được gỡ.
- Thư mục `docs/handoff/inv-count-merge/` chưa được track và không nằm trong commit merge.

## Phân công

| Task                                            | Thực hiện                                       | Model / effort | Ghi chú                                                        |
| ----------------------------------------------- | ----------------------------------------------- | -------------- | -------------------------------------------------------------- |
| 01 Merge, quy tắc backend, rag-service, gateway | Claude (điều phối)                              | Opus, cao      | Quyết định cấu trúc                                            |
| 02 Infra                                        | Dự kiến Codex medium → **Claude Sonnet medium** |                | Codex hết usage limit ngay khi chạy (mở lại 5:48), chưa sửa gì |
| 03 Web (2 vòng)                                 | Dự kiến Codex medium → **Claude Sonnet medium** |                | Như trên                                                       |
| 04 Docs                                         | Claude Sonnet, low                              |                |                                                                |

## Quyết định PM đã áp dụng

1. **Backend đã port giữ OURS.** Các thư mục auth, customer, inventory, order, payment, product, report và ragpos-common có diff bằng 0 so với HEAD. 208 file JPA của theirs bị loại. Các file theirs xóa được khôi phục: Dockerfile từng service, `inventory V1__initial_schema.sql`, `infra/neo4j/init.cypher`.
2. **Migration**:
    - Bỏ `auth_db/003_more_permissions.sql` (trùng với `003_customer_product_permissions`).
    - Bỏ `sales_db/002_discount_policies.sql` (theo D8).
    - Nhận `knowledge_db/**` (pgvector).
3. **rag-service**: nhận module luật Java của theirs (pgvector, không dùng Neo4j).
    - `ragpos.security.enabled: true`, session-check remote, public-paths cho swagger. Cấu hình giống report vì ragpos-common bản ours mặc định tắt security.
    - Giữ springdoc. Bỏ starter neo4j vì BOM spring-ai đã bị theirs gỡ.
    - Chấp nhận việc theirs xóa `services/rag-service/Dockerfile`, vì compose build rag qua `services/Dockerfile`.
    - Chỉ sửa test: `RagOpenApiTests` kế thừa `LawDatabaseTest` thay cho H2/Neo4j. Assertion giữ nguyên.
4. **Gateway**: giữ bản HEAD, chỉ thêm route `/api/law/**` tới `RAG_SERVICE_URL`. Không route `/api/discounts`.
5. **Web**: giữ web hiện tại và chỉ nhận các màn có contract khớp backend ours: returns, reports, law, customers. Chi tiết ở [03-web.md](03-web.md).

## Kiểm chứng

- `git ls-files -u` rỗng. Không còn marker.
- rag-service `mvnw test`: **12/12 PASS**, chạy trên Testcontainers `pgvector/pgvector:pg16`.
- api-gateway `mvnw test`: **4/4 PASS**.
- Web: `tsc --noEmit`, `lint`, `build` (24 route) sạch. Điều phối đã chạy lại `tsc`.
- Infra:
    - `docker compose config -q` cho cả hai file compose: OK.
    - Postgres chạy thật: `verify.psql` và `smoke.psql` PASS; chạy lại initdb idempotent. Xem [02-infra.md](02-infra.md).
- Không chạy lại test 7 service backend, vì nội dung giống hệt HEAD.

## Cần PM duyệt hoặc quyết định

1. **Returns trên web**: bước nhận hàng gọi `POST /return-receipts/{id}/confirm`, endpoint này không có ở ours, và request còn thiếu `Idempotency-Key`. Tìm đơn dùng `?q=`, trong khi ours lọc theo `orderNumber`. --> sửa web theo ours
2. `scripts/seed-demo.mjs` và `scripts/e2e-smoke.mjs` viết theo API theirs, nên chạy với backend ours sẽ hỏng. Hai script chưa được đưa vào CI. --> Chọn sửa theo ours
3. Neo4j chỉ còn là hạ tầng, không còn code nào dùng. Có dọn hẳn không? Hiện `compose.yaml` cloud vẫn đòi `NEO4J_*`. --> Giữ Neo4j
4. Postgres local đã đổi sang `pgvector/pgvector:pg16`. Volume cũ vẫn dùng được vì cùng major. **DB cloud phải có extension `vector`** trước khi chạy migration `knowledge_db/002`. --> Giữ
5. Web: `components/access.tsx` thêm ánh xạ role thật sang role demo để các màn ours còn compile. Đây là thay đổi hành vi nhỏ. --> bỏ ánh xạ role demo, bỏ giao diện demo, tạo đủ số tài khoản với đủ role của app + tài khoản đầy đủ thông tin. **PM chốt: tách thành task riêng (T-INV-M5), làm sau khi commit merge.**
6. Docs: `api-contracts.md`, `decisions.md` và `traceability.md` của theirs mô tả backend JPA nên phần lớn sai trên nhánh này (xem [04-docs.md](04-docs.md)). README ghi 44 bảng, trong khi `database.md`/verify.psql ghi 47/63. Cần sửa thống nhất. --> thống nhất theo mô tả backend JPA. **PM làm rõ: docs mô tả theo code thực tế trên nhánh này.**

## Vòng sau merge: thực hiện quyết định PM (UNSTAGED, tách khỏi merge đã stage)

Index vẫn là cây merge `ee8d4c3`. Các sửa dưới đây nằm ở working tree, nên có thể commit thành một commit riêng ngay sau commit merge.

| Mục | Việc | Thực hiện | Handoff |
|---|---|---|---|
| 1 | Web màn trả hàng theo API ours: tìm đơn bằng `orderNumber`, Idempotency-Key, nhận hàng một bước (bỏ `/confirm`), danh sách phiếu dạng List | Claude Sonnet, medium | [05-web-returns.md](05-web-returns.md) |
| 2 | `seed-demo.mjs`, `e2e-smoke.mjs`, `lib/ragpos-client.mjs` theo API ours | Claude Sonnet, high | [06-scripts.md](06-scripts.md) |
| 6 | Docs theo code thực tế: api-contracts, decisions, traceability, database, README, HUONG_DAN_DEPLOY_VERCEL, environment. Thống nhất **63 bảng** | Claude Sonnet, medium | [07-docs.md](07-docs.md) |
| T21 (F2) | PM duyệt thêm `orderItemId` vào `FindOrder.Item` và SQL `findItems`. Thêm assertion test. Bỏ đường vòng đọc DB ở bước 5.2 của `e2e_flow.py`. Web: `orderItemId` thành bắt buộc | Claude Opus (điều phối) | (ở đây) |
| Infra | Thêm `CUSTOMER_SERVICE_URL` cho web trong cả hai compose, vì merge đưa vào màn customers | Claude Opus | (ở đây) |

Ghi chú: các agent đều bị ngắt một lần do hết hạn mức 5 giờ và đã chạy tiếp từ chỗ dừng. Codex vẫn hết lượt trong suốt vòng này.

### Kiểm chứng
- order-service `mvnw test`: **83/83 PASS**, chạy với PostgreSQL thật (`SALES_TEST_JDBC_URL`, container tạm đã xóa).
- Web: `tsc --noEmit`, `lint`, `build` sạch (agent đã chạy; điều phối chạy lại tsc và lint sau khi sửa `types/order.ts`).
- Scripts: chạy trên stack cô lập `ragpos_scr`, đã build sau thay đổi `orderItemId`. Seed chạy 2 lần (idempotent). Smoke **15/15 PASS**, gồm trả hàng, kiểm kê và hỏi đáp luật. Đã `down -v`.
- `docker compose config -q` cho cả hai file compose: OK, dùng env giả tạm thời.
- `scripts/e2e.sh` (sau commit `c956b65`): **38/38 PASS**, gồm bước 5.2 (`orderItemId` có trong `GET /api/orders/{id}`, không còn đọc DB). Stack `ragpos_e2e` đã được dọn.

### Còn mở
- **ĐÃ SỬA (working tree, chưa commit):** thêm `AUTH_SERVICE_URL`, `PRODUCT_SERVICE_URL` vào env web của hai compose. Lỗi cũ: `web/proxy.ts` đọc `AUTH_SERVICE_URL` và `PRODUCT_SERVICE_URL`, nhưng compose chỉ đặt `AUTHENTICATION_SERVICE_URL` và không có `PRODUCT_SERVICE_URL`. Vì vậy proxy web trong container gọi auth/product sẽ rơi về `127.0.0.1`.
- Web trả hàng: order API không có `quantityScale`, nên form cố định 3 chữ số thập phân.
- F1 (filter dùng `getRequestURI()`) và B3/F8 (`BOOTSTRAP_ADMIN_PASSWORD` chưa có trong compose) vẫn còn, đã ghi trong decisions.md.
- Docs chưa rà: `BAO_CAO_KIEM_THU.md` (còn ghi 51 bảng, Neo4j, "FR-POS05/QR/POS11 chưa triển khai"), `SALES_POS_INTEGRATION.md`, `docs/sales-payment/*`, đoạn `neo4j-init` trong environment.md, đoạn "DemoProvider" trong database.md (liên quan T-INV-M5).
- T-INV-M5 (bỏ giao diện demo, tạo tài khoản đủ role): task riêng, làm sau khi commit merge.
