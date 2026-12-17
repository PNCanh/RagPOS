# 02 - Infra (merge feat/inv-count-adjust vào merge/inv-count-adjust)

## Trạng thái
Xong. Không còn conflict marker trong các file infra. Không chạm `web/`, `docs/` (trừ file này), `services/*/src`, `services/*/pom.xml`. Không chạy lệnh ghi index.

Nguyên tắc: lấy OURS làm gốc; chỉ thêm những gì module law của rag-service (pgvector, `LLM_*`, JWT/session) cần. Các hunk auto-merge chỉ phục vụ backend JPA của theirs bị hoàn tác.

## Quyết định theo file
| File | Quyết định |
|---|---|
| `compose.yaml` | Lấy HEAD. Chỉ sửa khối `rag-service`: build qua `services/Dockerfile` (context `.`, `SERVICE_NAME: rag-service`, vì pom rag giờ phụ thuộc `ragpos-common`); thêm `JWT_SECRET`, `JWT_ISSUER`, `INTERNAL_AUTH_SECRET`, `RAGPOS_SESSION_CHECK: remote`, `AUTHENTICATION_SERVICE_URL`, `LLM_*` (6 biến); bỏ `SPRING_NEO4J_*` và `depends_on: neo4j-init`. Giữ nguyên `neo4j-init`. Không đổi port/healthcheck/thứ tự phụ thuộc của service khác. |
| `compose.local.yaml` | Lấy HEAD. Image postgres đổi sang `pgvector/pgvector:pg16@sha256:e6d8e5e3...4a30` (migration knowledge_db/002 cần `CREATE EXTENSION vector`; ghim digest như bản cũ). Khối `rag-service` sửa như trên (giữ `depends_on: postgres`). Giữ nguyên container `neo4j`, `neo4j-init` và volume neo4j. |
| `.env.example` | HEAD + khối `LLM_*` (kèm `LLM_EMBEDDINGS_PATH`, `LLM_CHAT_PATH`) của theirs. Không lấy các dòng port trùng lặp/bỏ NEO4J do auto-merge. |
| `cloud.env.example` | HEAD + 6 biến `LLM_*`. Giữ NEO4J_* và `KNOWLEDGE_DATABASE_*` như ours. |
| `Dockerfile` (root) | Khôi phục đúng HEAD. Vòng lặp `*-service/ api-gateway/` đã build rag-service; hunk theirs chỉ là comment/sắp xếp. |
| `services/Dockerfile` | Khôi phục đúng HEAD (đã đủ cho `SERVICE_NAME=rag-service`: cài `ragpos-common` trước khi build). |
| `.github/workflows/verify.yml` | HEAD. `rag-service` đã có trong matrix của ours; thêm nó vào danh sách bước "Install ragpos-common" và "Require PostgreSQL integration tests". Rag test dùng Testcontainers `pgvector/pgvector:pg16` (runner ubuntu có Docker) nên không cần service container Postgres. KHÔNG thêm job `e2e` của theirs (chạy `e2e-smoke.mjs`/`seed-demo.mjs`) theo rule 2; đã gỡ khỏi file auto-merge. Hai job `database`, `frontend` giữ như ours; không lấy job `common` của theirs (ours không có). |
| `infra/postgres/initdb/10-ragpos.sh` | Khôi phục HEAD (glob `[0-9]*.sql` không lấy `ddl/*.sql`, đúng ý; `\ir ddl/...` trong 002 vẫn chạy được). |
| `infra/postgres/checks/verify.psql` | HEAD + phần kiểm tra knowledge_db của theirs (5 bảng, extension vector/unaccent, cấu hình `vi`, cột legal_*, index hnsw, version `002_legal_graph`). Bỏ phần kiểm `discount_policies` và `sales_db <> 8` (trả về 7). Nhãn PASS đổi "60" thành "63" (đã đếm thực tế: 11+7+1+15+7+6+11+5). Giữ các `\ir verify_*_003/004` của ours. |
| `infra/postgres/migrations/README.md` | HEAD + một câu về pgvector/extension cho `knowledge_db/002_legal_graph.sql`. Tham chiếu `sales_db/002_discount_policies.sql` của theirs bị bỏ. |
| `infra/postgres/schema-catalogue.json` | Giữ 3 bảng legal_* (migration 002_legal_graph); gỡ mục `discount_policies` (sales_db). JSON vẫn hợp lệ. |
| `scripts/start-local.sh`, `start-local.ps1` | Khôi phục HEAD: bản theirs bỏ NEO4J_PASSWORD/cổng NEO4J (ours compose vẫn bắt buộc) và đổi `APP_ENV`, timeout, thông điệp theo backend của theirs. |
| Migration tham chiếu | Không còn tham chiếu tới `sales_db/002_discount_policies` hay `auth_db/003_more_permissions` trong infra/CI/compose (grep sạch). |

## Kiểm chứng
- `grep -rn '<<<<<<<\|>>>>>>>'` trên toàn bộ file của tôi: không có kết quả.
- Docker chạy được (29.10.1). `docker compose -f compose.local.yaml config -q` và `docker compose -f compose.yaml config -q` với env tạm (điền giá trị giả vào `.env.example` / `cloud.env.example`, nằm ở scratchpad, không để lại trong repo): cả hai exit 0.
- Chạy thật postgres từ `compose.local.yaml` (project `ragpos-infra-chk`, port 55433, đã `down -v`): `verify.psql` PASS ("8 databases, 60 public tables" trước khi đổi nhãn; tổng đếm thực 63), `smoke.psql` PASS, chạy lại `10-ragpos.sh` idempotent (002_legal_graph "already applied; skipped"), knowledge_db có extension `vector`, `unaccent`, 5 bảng.
- `bash -n infra/postgres/initdb/10-ragpos.sh` và `bash -n scripts/start-local.sh`: OK.
- `verify.yml` parse bằng PyYAML: jobs `database`, `backend`, `frontend`; matrix gồm `rag-service`.
- Chưa chạy `mvn verify` của rag-service và chưa `docker build` image rag (ngoài phạm vi, cần agent backend).
- Sau khi đổi nhãn "63" tôi không chạy lại verify.psql đầy đủ (chỉ đổi chuỗi trong SELECT cuối).

## Câu hỏi mở cho PM
1. Neo4j: không còn code ours nào dùng nó ngoài hạ tầng (python `src/main/*.py` không nhắc neo4j; chỉ `scripts/e2e.sh`, compose, CI, README, `RagOpenApiTests`/`RagServiceApplicationTests` bản cũ). Tôi giữ nguyên container `neo4j`/`neo4j-init` và biến NEO4J_*; rag Java không dùng. Hệ quả: `compose.yaml` (cloud) vẫn đòi `NEO4J_URI/USERNAME/PASSWORD` dù `neo4j-init` không còn ai phụ thuộc. Có muốn dọn hẳn Neo4j sau merge không?
2. `services/rag-service/Dockerfile` (của ours) còn tồn tại và hỏng với pom mới (không có `ragpos-common` trong context); compose giờ không dùng nó. Nên xóa hoặc để agent backend quyết định.
3. `scripts/start-local.*` của ours không sinh `INTERNAL_AUTH_SECRET` và các credential nội bộ mà compose bắt buộc (`:?`); đây là tình trạng có sẵn của ours, không phải do merge. Chưa sửa.
4. `scripts/e2e.sh` (ours) vẫn tham chiếu NEO4J_HTTP_PORT; không sửa vì nhất quán với việc giữ Neo4j.
5. `docs/` mô tả (database.md, environment.md) do agent docs xử lý: cần nhất quán với "63 bảng", image pgvector và biến `LLM_EMBEDDINGS_PATH`/`LLM_CHAT_PATH`.
