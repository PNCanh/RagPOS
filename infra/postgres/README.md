# PostgreSQL theo Word 5.1–5.2

Baseline có 8 database độc lập, 44 bảng nghiệp vụ và 7 bảng hạ tầng cục bộ = 51 bảng public. Sau các migration hiện tại có 60 bảng public. `schema-catalogue.json` là danh mục cột trích từ Word; `checks/verify.psql` kiểm tra kiểu/cột và quyền database. Khởi tạo do `bootstrap.psql` quản lý; schema `ragpos_meta` chứa phiên bản riêng mỗi database. Không có FK liên database.

Local Compose gọi `initdb/10-ragpos.sh` để nạp baseline, đặt mật khẩu role riêng từ biến môi trường rồi chạy migration theo thứ tự phiên bản trong từng database. Volume cũ cần chạy lại script initdb thủ công. Không chạy đồng thời migration Inventory cũ: `SPRING_FLYWAY_ENABLED` mặc định false. Không sửa checksum V1 cũ; file legacy được giữ để tham khảo môi trường cũ.

Dùng `scripts/start-local.ps1` hoặc `scripts/start-local.sh` ở root dự án. Hướng dẫn cloud/Neon, backup và thay đổi schema: `docs/database.md` ở root. Không đưa file Compose/database Starter cũ vào root RagPOS vì sẽ có hai bộ cấu hình không tương thích.
