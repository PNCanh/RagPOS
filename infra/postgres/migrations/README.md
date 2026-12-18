# Thay đổi sau baseline

Không sửa schema đã khởi tạo rồi mong Docker tự chạy lại. Tạo file mới trong thư mục con theo database, ví dụ `migrations/product_db/002_add_description.sql`, có `BEGIN; ... COMMIT;` và ghi phiên bản vào `ragpos_meta.schema_migrations` trong cùng giao dịch. Kiểm tra phiên bản trước khi áp dụng. Chạy `docker compose exec -T postgres psql -U postgres -d product_db -v ON_ERROR_STOP=1 -f /db/migrations/product_db/002_add_description.sql`. Thử trên database khôi phục từ backup trước, commit migration và hướng dẫn vào Git. Local Compose tự áp dụng các migration trên volume mới. Với volume cũ, sau khi sao lưu, chạy lại:

    docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres bash /docker-entrypoint-initdb.d/10-ragpos.sh

Auth 003 bổ sung bốn quyền và tám ánh xạ OWNER/MANAGER. Chạy `checks/verify_auth_003.psql` trên `auth_db` sau 002 và 003. Với database ngoài Compose, chủ database áp dụng từng migration theo phiên bản. Lệnh tạo extension (`vector`, `unaccent`) của `knowledge_db/002_legal_graph.sql` đặt ở đầu file, chạy trước `SET LOCAL ROLE`, nên Postgres phải có sẵn pgvector (compose.local.yaml dùng image `pgvector/pgvector`).
