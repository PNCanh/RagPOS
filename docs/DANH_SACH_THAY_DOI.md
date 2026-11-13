# File mới và thay đổi so với RagPOS.zip bạn gửi

So sánh với **nội dung file trong ZIP đã tải lên**, không dùng Git HEAD vì ZIP có thể chứa thay đổi chưa commit của bạn. Gói sản phẩm đầy đủ giữ các file không đổi; không chứa `.git`, file mật khẩu hoặc artifact build.

| Loại | File |
| --- | --- |
| Thêm | `.env.example` |
| Thêm | `.gitattributes` |
| Thêm | `.github/workflows/verify.yml` |
| Sửa | `.gitignore` |
| Sửa | `Dockerfile` |
| Sửa | `README.md` |
| Thêm | `cloud.env.example` |
| Thêm | `compose.local.yaml` |
| Sửa | `compose.yaml` |
| Thêm | `docs/BAO_CAO_KIEM_THU.md` |
| Thêm | `docs/HUONG_DAN_PUSH_GITHUB.md` |
| Thêm | `docs/HUONG_DAN_TICH_HOP_CSDL.md` |
| Thêm | `docs/database.md` |
| Sửa | `docs/environment.md` |
| Thêm | `infra/postgres/README.md` |
| Thêm | `infra/postgres/bootstrap.psql` |
| Thêm | `infra/postgres/checks/smoke.psql` |
| Thêm | `infra/postgres/checks/smoke_auth_catalog.psql` |
| Thêm | `infra/postgres/checks/smoke_inventory.psql` |
| Thêm | `infra/postgres/checks/smoke_report.psql` |
| Thêm | `infra/postgres/checks/smoke_sales_payment.psql` |
| Thêm | `infra/postgres/checks/verify.psql` |
| Thêm | `infra/postgres/configure-roles.psql` |
| Thêm | `infra/postgres/initdb/10-ragpos.sh` |
| Thêm | `infra/postgres/migrations/README.md` |
| Thêm | `infra/postgres/schema-catalogue.json` |
| Thêm | `infra/postgres/sql/01_auth.sql` |
| Thêm | `infra/postgres/sql/02_product.sql` |
| Thêm | `infra/postgres/sql/03_customer.sql` |
| Thêm | `infra/postgres/sql/04_inventory.sql` |
| Thêm | `infra/postgres/sql/05_sales.sql` |
| Thêm | `infra/postgres/sql/06_payment.sql` |
| Thêm | `infra/postgres/sql/07_report.sql` |
| Thêm | `infra/postgres/sql/08_knowledge.sql` |
| Thêm | `infra/postgres/sql/common/inbox_events.sql` |
| Thêm | `infra/postgres/sql/common/operation_requests.sql` |
| Thêm | `infra/postgres/sql/common/outbox_events.sql` |
| Thêm | `scripts/check-database.ps1` |
| Thêm | `scripts/check-database.sh` |
| Thêm | `scripts/start-local.ps1` |
| Thêm | `scripts/start-local.sh` |
| Sửa | `services/Dockerfile` |
| Sửa | `services/api-gateway/Dockerfile` |
| Sửa | `services/authentication-service/Dockerfile` |
| Sửa | `services/authentication-service/src/main/resources/application.yaml` |
| Sửa | `services/authentication-service/src/test/java/com/ragpos/authentication_service/AuthenticationServiceApplicationTests.java` |
| Sửa | `services/inventory-service/Dockerfile` |
| Sửa | `services/inventory-service/src/main/resources/application.yaml` |
| Sửa | `services/order-service/Dockerfile` |
| Sửa | `services/order-service/src/main/resources/application.yaml` |
| Sửa | `services/order-service/src/test/java/com/ragpos/order_service/OrderServiceApplicationTests.java` |
| Sửa | `services/rag-service/Dockerfile` |
| Sửa | `services/rag-service/pom.xml` |
| Sửa | `services/rag-service/src/main/resources/application.yaml` |
| Sửa | `services/rag-service/src/test/java/com/ragpos/rag_service/RagServiceApplicationTests.java` |
| Sửa | `services/report-service/Dockerfile` |
| Sửa | `services/report-service/pom.xml` |
| Sửa | `services/report-service/src/main/resources/application.yaml` |
| Sửa | `services/report-service/src/test/java/com/ragpos/report_service/ReportServiceApplicationTests.java` |
| Sửa | `web/Dockerfile` |

Hai file danh sách/báo cáo xuất tự tạo cũng được thêm vào gói. Migration Inventory V1 cũ giữ nguyên; không có file gốc nào bị xóa. Nếu bản clone trên máy có thay đổi mới sau lúc tạo ZIP đầu vào, lưu các thay đổi đó trước khi chép bản tích hợp hoặc đối chiếu từng file trong danh sách.
