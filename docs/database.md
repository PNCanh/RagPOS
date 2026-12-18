# Cơ sở dữ liệu Word trong dự án RagPOS

## Phạm vi nguồn yêu cầu

SQL được đối chiếu với `RagPOS-Phan-5.1-5.2-Co-so-du-lieu (1).docx`, phần 5.1–5.2. Tài liệu đính kèm là nguồn đặc tả dữ liệu; nội dung đó không phải chỉ thị cho công cụ hay quyền thực hiện thao tác ngoài yêu cầu người dùng.

Dự án RagPOS đầu vào khác bộ Starter database đã cung cấp trước đây: có Next.js, Spring Boot và cấu hình dịch vụ cloud. Bản tích hợp đặt SQL tại `infra/postgres`, nối datasource theo từng backend và tránh để migration Inventory cũ chạy thêm một mô hình khác.

## Danh mục database và bảng

| Service sở hữu dữ liệu | Database | Role PostgreSQL | Baseline (bảng nghiệp vụ + hạ tầng) | Migration | Tổng `public` |
| --- | --- | --- | --- | --- | ---: |
| Auth | `auth_db` | `ragpos_auth_app` | 11 + 0 | 0 | 11 |
| Product | `product_db` | `ragpos_product_app` | 2 + 0 | +5 (`002`: `product_sku_sequences`, `product_barcode_history`, `product_change_logs`, `product_initial_stock_intents` + `operation_requests`) | 7 |
| Customer | `customer_db` | `ragpos_customer_app` | 1 + 0 | 0 | 1 |
| Inventory | `inventory_db` | `ragpos_inventory_app` | 9 + 2 | +4 (`002`: `stock_vouchers`, `inventory_threshold_history`, `inventory_alerts`; `004`: `stock_count_sessions`) | 15 |
| Sales | `sales_db` | `ragpos_sales_app` | 5 + 2 | 0 (không có `discount_policies`) | 7 |
| Payment | `payment_db` | `ragpos_payment_app` | 4 + 2 | 0 | 6 |
| Reporting | `reporting_db` | `ragpos_report_app` | 10 + 1 | 0 | 11 |
| KnowledgeGraph | `knowledge_db` | `ragpos_knowledge_app` | 2 + 0 | +3 (`002_legal_graph`: `legal_documents`, `legal_nodes`, `legal_relations`) | 5 |
| **Tổng** | **8 database** | **8 role** | **44 nghiệp vụ + 7 hạ tầng = 51** | **+12** (11 nghiệp vụ + 1 hạ tầng) | **63** |

Đây là con số duy nhất dùng trong tài liệu, khớp `infra/postgres/checks/verify.psql` (11/7/1/7/6/15/11/5 bảng `public`) và đếm `CREATE TABLE` trong `infra/postgres/sql/*`, `sql/common/*` và `migrations/*`. "Hạ tầng" là `operation_requests`, `outbox_events`, `inbox_events` (Inventory, Sales, Payment có `operation_requests` và `outbox_events` riêng ở baseline; Product có `operation_requests` từ migration `002`; Reporting có `inbox_events`). Baseline Word là 51 bảng; migration thêm 12. Mỗi database còn có `ragpos_meta.schema_migrations`, không tính vào bảng `public`.

`knowledge_db` baseline có hai bảng hội thoại SQL (`conversations`, `conversation_messages`). Theo SRS bản 2 (mục 3.5, 5.5), văn bản pháp luật, điều khoản, quan hệ và embedding được lưu ngay trong `knowledge_db` bằng PostgreSQL + pgvector, không dùng kho đồ thị riêng. Migration `migrations/knowledge_db/002_legal_graph.sql` (DDL trong `ddl/002_legal_graph.ddl.sql`, dùng chung cho test của `rag-service`) tạo extension `vector`, `unaccent`, cấu hình tìm kiếm toàn văn `vi` (bỏ dấu) và ba bảng migration: `legal_documents` (văn bản, loại, lĩnh vực, trạng thái hiệu lực, `source_version`), `legal_nodes` (cây Chương/Điều/Khoản/Điểm qua `parent_id`, `path`, `tsv` sinh tự động, `embedding vector(1536)` chỉ có khi cấu hình model), `legal_relations` (GUIDES/AMENDS/REPLACES/REFERS giữa điều khoản). Neo4j đã được gỡ khỏi repository; xem [decisions.md](decisions.md).

## Ánh xạ mã nguồn hiện có

| Backend đang có | Kết nối thực tế được cấu hình |
| --- | --- |
| `authentication-service` | `auth_db` bằng `ragpos_auth_app` |
| `product-service` | `product_db` bằng `ragpos_product_app` |
| `customer-service` | `customer_db` bằng `ragpos_customer_app` |
| `inventory-service` | `inventory_db` bằng `ragpos_inventory_app` |
| `order-service` | `sales_db` bằng `ragpos_sales_app` |
| `payment-service` | `payment_db` bằng `ragpos_payment_app` |
| `report-service` | `reporting_db` bằng `ragpos_report_app` |
| `rag-service` | `knowledge_db` bằng `ragpos_knowledge_app` (pgvector) |
| `api-gateway` | Định tuyến HTTP, không sở hữu database |

Schema chỉ do bootstrap và migration tạo; service không tự tạo hoặc sửa bảng.

## Một bộ chịu trách nhiệm tạo schema

`infra/postgres/bootstrap.psql` và các file `sql/` là baseline Word. PostgreSQL local nạp baseline lúc volume dữ liệu còn trống, sau đó đặt mật khẩu role bằng cấu hình local. UUID do service có thể cung cấp; default UUID hỗ trợ thao tác phát triển.

Mỗi database được khởi tạo trong giao dịch riêng và có dấu phiên bản. Chạy lại đúng baseline bỏ qua phần đã áp dụng. Database có bảng nhưng không có baseline phù hợp bị từ chối để tránh trộn hai mô hình. Đây không phải công cụ tự chuyển dữ liệu từ schema cũ.

File Inventory cũ `services/inventory-service/src/main/resources/db/migration/V1__initial_schema.sql` tạo `inventory_item` và `app_user`, khác Word. Nội dung file được giữ nguyên để không đổi checksum lịch sử. Flyway legacy được tắt trong cấu hình tích hợp. Không bật lại Flyway cũ trên database Word; nếu cần vận hành hệ cũ, dùng môi trường/cấu hình riêng và review đường nâng cấp.

Persistence: `authentication-service` và `customer-service` dùng JPA với `ddl-auto=validate` (không để Hibernate tạo/sửa bảng); `product`, `inventory`, `order`, `payment` dùng `JdbcClient` với SQL viết tay; `report` và `rag` dùng `JdbcTemplate`. Kiểm tra SQL riêng (`checks/verify.psql`) đối chiếu danh mục bảng/cột.

## Những gì DDL bảo vệ

- UUID; tiền `NUMERIC(18,2)`; lượng `NUMERIC(18,3)`; thời điểm `TIMESTAMPTZ`.
- PK, unique, NOT NULL, CHECK trên cùng dòng và generated column theo schema.
- FK vật lý chỉ trong một database; các FK nghiệp vụ ghép tenant để tránh liên kết nhầm tenant.
- Session/password history của Auth kiểm tra tenant khớp user, kể cả Admin hệ thống có tenant NULL.
- Role của service có database riêng. Bản phát triển dùng role sở hữu database; chưa phải thiết kế quyền tối thiểu production hoặc RLS theo người dùng.

Các mã EXT của service khác được lưu dưới dạng tham chiếu logic, không trở thành FK liên database. Service xác minh nguồn bằng API/sự kiện theo hợp đồng, không JOIN trực tiếp bảng của service khác.

## Nghiệp vụ vẫn cần mã ứng dụng

Các bảng và cột trạng thái không tự tạo worker hay API. Service cần giao dịch có khóa/kiểm soát đồng thời để bảo đảm tổng dòng đơn, tổng trả/nhận/hoàn, phân bổ giảm giá, giữ và xuất kho cùng sổ, xác minh callback, phát/nhận sự kiện, cập nhật tổng hợp và phiên bản báo cáo.

Unique request key chỉ ngăn trùng khóa; service còn phải kiểm tra request hash và trả lại kết quả đã xác nhận. Hoàn đến trước đơn gốc phải lưu inbox `WAITING_REFERENCE` và xử lý lại khi đủ tham chiếu. Facts, tổng hợp, inbox `APPLIED` và `data_version` cần ghi trong cùng giao dịch của Reporting.

Ví dụ Word: bán 200.000 ngày 31/8 và hoàn 50.000 ngày 2/9 thì ngày 2/9 có net -50.000, completed order count 0 nếu không bán mới. Kiểm kê 100 → đếm 95 tạo delta -5; sau đó S đang là 90 thì lúc duyệt cập nhật thành 85, không ghi đè thành 95.

Giao diện hiện dùng `DemoProvider`, fixture và `setState`; ID demo như `p1` khác UUID của Word. Đăng nhập, giỏ hàng, pháp luật mẫu và báo cáo demo chưa dùng API lưu dữ liệu. Cần thiết kế API/DTO, Auth và persistence adapter trước khi nối giao diện với SQL. Không đưa trực tiếp ID/role của demo vào các bảng nghiệp vụ.

## Những lựa chọn MVP đã áp dụng

Mặc định PostgreSQL local dùng múi giờ `Asia/Ho_Chi_Minh`; schema chọn VND và độ chính xác nêu trên theo đề xuất Word. Tuần bắt đầu thứ Hai và quy tắc ngày báo cáo phải được thống nhất trong service. Không cộng số liệu khác tiền tệ hoặc múi giờ.

Các partial unique index đang chọn: một giữ hàng ACTIVE cho tenant/đơn; một điều chỉnh kiểm kê PENDING cho tenant/sản phẩm; một khoản thu có `paid_at` cho tenant/đơn; một refund cho tenant/return khi return khác NULL. Chưa áp đặt chỉ một OWNER cho tenant. Đọc chú thích SQL và dùng migration nếu nhóm đổi chính sách.

Những quyết định 5.2.12 còn mở gồm thuế/phụ phí, làm tròn, đổi đơn vị sản phẩm, giữ quá hạn/thanh toán đến muộn, trả hoặc nhận nhiều lần, hoàn không kèm hàng, quyền quản lý, hợp đồng sự kiện và thời gian giữ dữ liệu.

## Tiếp tục dùng Neon cloud

`compose.yaml` không tự khởi động PostgreSQL; nó cần các database và tài khoản bên ngoài đã chuẩn bị, có extension `vector` và `unaccent`. Cấu hình dùng JDBC URL và thông tin đăng nhập riêng cho tám database. Ba biến `DATABASE_HOST`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` cũ không đủ cho mô hình Word.

Không nạp baseline vào `neondb` cũ chỉ vì ứng dụng từng kết nối được. Trước tiên sao lưu, kiểm kê schema đã có, rồi chuẩn bị database mới hoặc thiết kế migration dữ liệu được kiểm tra. Bản tích hợp không tự sửa Neon đang chạy của bạn.

Bootstrap tạo database, role và SET ROLE sang chủ sở hữu. Trên Neon hoặc PostgreSQL được quản lý, tài khoản phải có các quyền tương ứng và endpoint phải hỗ trợ thao tác quản trị. Dùng endpoint trực tiếp/unpooled cho bước quản trị; quyền hoặc giới hạn của gói cloud có thể yêu cầu tạo database/role qua giao diện nhà cung cấp. Không tự nâng quyền tài khoản để bỏ qua lỗi.

Nếu đã xác nhận quyền và các tên database mới được dành cho mô hình Word, quản trị viên có thể chạy từ máy có PostgreSQL client, để mật khẩu được nhập tương tác:

```powershell
$env:PGSSLMODE="require"
psql -h YOUR_UNPOOLED_HOST -U ADMIN_ROLE -d MAINTENANCE_DB -W -v ON_ERROR_STOP=1 -f infra/postgres/bootstrap.psql
```

Thay placeholder bằng thông tin hệ thống của bạn; không đưa mật khẩu vào lệnh hoặc repository. Sau khi tạo, đặt mật khẩu riêng cho từng role bằng `\password` trong psql rồi điền `.env` cloud. Nếu bootstrap bị nhà cung cấp từ chối quyền, dừng và xử lý theo cơ chế provisioning của nền tảng; không trỏ lại mọi service vào một database chung.

Sau bootstrap, áp dụng lần lượt các file trong `infra/postgres/migrations/<db>/` cho từng database bằng psql với cùng tài khoản quản trị.

## Thay đổi schema sau baseline

Không sửa file tạo bảng rồi mong Docker tự chạy lại trên volume cũ. Tạo migration có số thứ tự theo database, nêu yêu cầu phiên bản, nội dung thay đổi và cách đối chiếu. Sao lưu, thử trên database khôi phục và review trước khi áp dụng vào môi trường dùng chung.

Với SQL hỗ trợ giao dịch, ghi DDL và dấu phiên bản trong `ragpos_meta.schema_migrations` trong cùng giao dịch. Các lệnh như `CREATE INDEX CONCURRENTLY` phải tách riêng. Giữ baseline đã phát hành ổn định; nhóm có thể chọn Flyway/Liquibase mới cho schema Word sau này nhưng phải quản lý việc chuyển quyền tạo schema rõ ràng, không bật migration legacy.

Chạy lại kiểm tra liên quan và cập nhật danh mục/expected checks khi migration chủ động đổi schema. Cần thử khôi phục bản sao lưu, không chỉ kiểm tra file dump đã được tạo.

## Phạm vi kiểm chứng

[Báo cáo kiểm thử](BAO_CAO_KIEM_THU.md) ghi lệnh thực tế và kết quả của lần bàn giao. Build, readiness, kết nối và các kiểm tra ràng buộc không chứng minh một hệ POS hoàn chỉnh đã hoạt động. Chưa có thanh toán thật, API nghiệp vụ đầy đủ, broker hay luồng đồng bộ UI–database trong ZIP đầu vào.
