# Thay đổi sau baseline

Không sửa `sql/0N_*.sql` đã khởi tạo. Mọi thay đổi schema sau baseline nằm trong thư mục con theo database, ví dụ `migrations/sales_db/002_discount_policies.sql`, dạng `BEGIN; ... COMMIT;`, tự kiểm tra phiên bản trong `ragpos_meta.schema_migrations` trước khi áp dụng và ghi phiên bản trong cùng giao dịch (xem `auth_db/002_seed_auth_catalog.sql`).

Khi Postgres khởi tạo volume lần đầu, `initdb/10-ragpos.sh` chạy bootstrap rồi áp dụng toàn bộ `migrations/<db>/*.sql` theo thứ tự tên file. Với volume đã có dữ liệu, áp dụng tay:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d sales_db -v ON_ERROR_STOP=1 -f /db/migrations/sales_db/002_discount_policies.sql
```

Khi migration thêm bảng hoặc cột, cập nhật `checks/verify.psql`, `schema-catalogue.json` và `docs/database.md` trong cùng commit. Lệnh tạo extension (`vector`, `unaccent`) đặt ở đầu file và chạy trước `SET LOCAL ROLE`.
