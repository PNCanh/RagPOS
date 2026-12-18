# T16 · Report service

**DONE** · Codex · 16/12/2026 · Nhánh `merge/conflict-pr11-pr15`. Đã port từ `af5194d` theo quyết định PM tại §6 của handoff 06. Đã chạy cả bộ test với PostgreSQL và kiểm tra riêng chế độ bỏ qua test khi thiếu DB.

## File thay đổi

Các đường dẫn dưới đây nằm trong `services/report-service/`, ngoài chính file handoff này. Chưa stage hoặc commit.

| Vị trí | File |
|---|---|
| Gốc và resources | `pom.xml`, `src/main/resources/application.yaml`, `src/test/resources/application-test.yaml` |
| Java chính, `adapter/in/web` | `InternalEventController.java`, `ReportController.java` |
| `adapter/out/client` | `SalesFeedClient.java`, `PaymentFeedClient.java`, `DefaultTenantAdapter.java` |
| `adapter/out/persistence` | `InboxRepository.java`, `ReportFactRepository.java`, `ReportQueryRepository.java`, `SnapshotExportRepository.java`, `SyncStateRepository.java` |
| `application/port/out` và `application/query` | `SourceFeeds.java`, `TenantPort.java`, `ReportViews.java` |
| `application/service` | `InboxProcessor.java`, `InboxRetryScheduler.java`, `InboxService.java`, `ReconciliationService.java`, `ReportIngestService.java`, `ReportQueryService.java`, `SnapshotExportService.java` |
| `configuration` | `ClientConfig.java`, `ReportProperties.java` |
| Java test | `ReportDatabaseTest.java`, `ReportIngestIntegrationTest.java`, `ReportQueryApiIntegrationTest.java`, `StubPortsConfig.java`, `TestTokens.java`, `ReportOpenApiTests.java`, `ReportServiceApplicationTests.java` |

Giữ `OpenApiConfig`, khối `springdoc` và các assertion của `ReportOpenApiTests`. Hai test có sẵn dùng profile `test` để nhận secret test và `session-check=local`. Môi trường chạy thật mặc định kiểm tra session từ xa.

## Hợp đồng inbox và đối soát

- **`POST /internal/events`** nhận `ragpos-common EventEnvelope` gồm `eventId, tenantId, sourceService, eventType, schemaVersion, aggregateType, aggregateId, occurredAt, payload`. Dùng `X-Internal-Token` với `INTERNAL_AUTH_SECRET`. Thiếu/sai secret trả 401. Thiếu thông tin sự kiện bắt buộc trả 400. Khi đã ghi inbox, trả 200 với `{eventRowId,status}`. Cần đọc `status` để biết kết quả áp dụng.
- **`OrderCompleted`** nhận camelCase của `af5194d` và JSON thực tế của `CashCheckoutPersistence.complete()` qua `@JsonAlias`. Payload gồm `tenant_id, order_id, order_number, completed_at, currency, total_amount, payment_id, stock_operation_id, items[]`. Mỗi dòng gồm `order_item_id, product_id, sku, product_name, unit, quantity, unit_price, line_total_amount`. Report ánh xạ `unit` sang `unitCode`, dùng `line_total_amount` làm doanh thu dòng và đọc được timestamp như `2026-08-31T18:30:00.123456+00:00`.
- **`RefundSucceeded`** nhận `{tenantId,refundId,orderId,refundedAt,amount,currency,items:[{orderItemId,returnedQuantity,allocatedAmount}]}`. Khi đơn chưa đến, status là `WAITING_REFERENCE`. Khi đơn đến, report dùng ngày hoàn tiền để ghi số liệu hoàn. Giao lại sự kiện đã áp dụng trả `APPLIED`; giao lại cùng khóa nhưng đổi payload lưu `conflict_data`. Hoàn vượt tiền đơn trả receipt `CONFLICT`. Payload không áp dụng được có thể trả receipt `FAILED`.
- **Đối soát** chạy mỗi 300.000 ms theo từng tenant đã có trong `report_sync_state`. Cả hai client dùng `InternalRestClientFactory` với `X-Internal-Token` và `X-Source-Service: report-service`. `GET /internal/orders/completed` gửi thêm `X-Tenant-Id`. `GET /internal/refunds/succeeded` theo hợp đồng `af5194d` trả feed nhiều tenant và report lọc `tenantId` từng dòng. Hai feed nhận `since` dạng ISO UTC, `page` từ 0, `size=200`; trả 200 `{items,page,totalPages}`. Bản ghi bổ sung đi qua cùng inbox với `source_channel=RECONCILIATION`.
- **Ngày và tiền tệ** mặc định `Asia/Ho_Chi_Minh` và `VND`. `DefaultTenantAdapter` cấp thông tin tại chỗ. CSV dùng UUID tenant ở dòng “Hộ kinh doanh”. Riêng kiểm tra session người dùng vẫn gọi auth theo cấu hình.

## API báo cáo

Các đường dẫn dưới đây có tiền tố `/api/reports`. JWT hợp lệ và quyền tương ứng là bắt buộc. Lỗi xác thực trả 401, thiếu quyền trả 403. Truy vấn và tra cứu snapshot/export dùng tenant của người gọi.

| Quyền | Endpoint | Dữ liệu và kết quả |
|---|---|---|
| `report.view` | `GET /revenue?from=&to=&groupBy=` | 200 với `rows,totals,sync,timeZone,currency`; nhóm theo `day`, `week` ISO hoặc `month`, có dòng giá trị 0 cho kỳ trống |
| `report.view` | `GET /products?from=&to=&sort=&productId=` | 200 với doanh thu và số lượng theo sản phẩm, số hoàn chưa phân bổ, tổng và trạng thái đồng bộ. `sort=revenue\|quantity`; `productId` tùy chọn |
| `report.view` | `POST /snapshots`, `GET /snapshots/{snapshotId}` | POST nhận `{reportType,from,to,groupBy?,sort?,productId?}`; loại `TIME` (mặc định) hoặc `PRODUCT`. Tạo trả 201 với dữ liệu đóng băng và `dataVersion`. Đọc trả 200 hoặc 404 |
| `report.export` | `POST /exports`, `GET /exports/{exportId}` | POST nhận `{snapshotId}` và header `Idempotency-Key`, trả 201 với `exportId` và trạng thái `READY`. Gọi lại tuần tự cùng khóa/snapshot trả cùng export. Thiếu khóa trả 400, tái sử dụng cho snapshot khác trả 409. Đọc trả 200 hoặc 404 |
| `report.export` | `GET /exports/{exportId}/file` | 200 `text/csv;charset=UTF-8`, attachment có BOM, metadata, các dòng và tổng được lấy từ snapshot. Không tìm thấy export của tenant trả 404 |

`from` và `to` là ngày ISO, tính cả hai đầu, tối đa 366 ngày. Khoảng ngày, kiểu nhóm, kiểu sắp xếp hoặc loại snapshot không hợp lệ trả 400.

## Kết quả kiểm thử

Chạy Maven Wrapper trên JDK 26, biên dịch với Java 21. Cả lệnh install và test dùng cùng `-Dmaven.repo.local=../report-service/target/maven-repository` từ thư mục module tương ứng.

| Lần chạy | Kết quả |
|---|---|
| `services/ragpos-common/mvnw.cmd -q -B install -DskipTests` | PASS, đã cài artifact trước khi build report |
| Test payload cash checkout trên PostgreSQL trước khi thêm alias | Tái hiện lỗi: mong đợi `APPLIED`, thực tế `FAILED` |
| `mvnw.cmd -q -B test`, có `REPORT_TEST_JDBC_URL`, PostgreSQL 16.11 | **9 đạt, 0 lỗi, 0 bỏ qua**. 4 ingest/đối soát, 3 API/snapshot/CSV, 1 OpenAPI và 1 context |
| Cùng lệnh, bỏ `REPORT_TEST_JDBC_URL` | **2 đạt, 7 bỏ qua, 0 lỗi**. OpenAPI và context chạy trên H2 |

Test snake_case gửi payload qua HTTP MockMvc, kiểm tra mã đơn, payment, stock operation, timestamp chính xác tới microsecond, dữ liệu dòng bán và doanh thu theo ngày/sản phẩm vào 01/09 tại Việt Nam. Test PostgreSQL dùng schema tạm với DDL thật từ repo.

Đã dừng PostgreSQL tạm và xóa file mật khẩu. Bộ kiểm tra tự động của môi trường chặn lệnh xóa đệ quy thư mục `services/report-service/target/pg-test`; binary và thư mục dữ liệu thử còn trong `target/` đã được Git bỏ qua.

## Needs from T17

1. Build report từ gốc repo với `services/Dockerfile`. CI và Docker cài `ragpos-common` trước report trong cùng Maven repo.
2. Trong compose, truyền cho report `JWT_SECRET` (cùng khóa HS256 của auth, ít nhất 32 byte), `JWT_ISSUER=ragpos-auth` hoặc issuer thực tế, `INTERNAL_AUTH_SECRET` đồng bộ với auth/order/payment, `RAGPOS_SESSION_CHECK=remote`, `AUTHENTICATION_SERVICE_URL=http://authentication-service:8081`, `ORDER_SERVICE_URL=http://order-service:8083`, `PAYMENT_SERVICE_URL=http://payment-service:8088`. Duy trì `SERVER_PORT=8085`, `SPRING_DATASOURCE_URL` của `reporting_db`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SWAGGER_ENABLED` theo môi trường. Hai biến tùy chọn là `REPORT_RECONCILE_INTERVAL_MS=300000` và `REPORT_INBOX_RETRY_INTERVAL_MS=60000`.
3. Gateway cần `REPORT_SERVICE_URL=http://report-service:8085` và route `/api/reports/**` giữ nguyên path. Giữ route hiện có `/api-docs/report-service` tới `/v3/api-docs`. `/internal/events` chỉ cần kết nối mạng nội bộ.
4. Order và payment cần `ragpos.outbox.enabled=true`, `ragpos.outbox.target-url=http://report-service:8085/internal/events` và `ragpos.outbox.source-service` lần lượt là `order-service`, `payment-service`. Có thể truyền trực tiếp bằng Spring env `RAGPOS_OUTBOX_ENABLED`, `RAGPOS_OUTBOX_TARGETURL`, `RAGPOS_OUTBOX_SOURCESERVICE`.
5. Dùng baseline của `reporting_db` đã khai báo trong `infra/postgres/bootstrap.psql`: chạy `sql/common/inbox_events.sql` trước `sql/07_report.sql`. Quyền `report.view` và `report.export` đã có trong `migrations/auth_db/002_seed_auth_catalog.sql`. T16 không cần migration mới.
6. Bật PostgreSQL cho job CI report và truyền `REPORT_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/postgres?user=postgres&password=ci-only-test` theo cấu hình CI hiện tại. Hai file Surefire của report khớp `TEST-*IntegrationTest.xml` (số ít); bước kiểm tra CI hiện dùng hậu tố `IntegrationTests.xml`.

## Vấn đề mở và phát hiện

- Bộ test đã chạy với DB thật và feed giả lập. T18 còn bước E2E với relay, hai feed thật và session từ xa. T14 cần thống nhất feed refund nhiều tenant nêu trên. Đối soát chỉ phát hiện thiếu dữ liệu sau khi report đã biết tenant.
- Hai đường xử lý cạnh tranh kế thừa từ `af5194d` (`InboxService.record` và `SnapshotExportService.createExport`) bắt `DuplicateKeyException` rồi truy vấn tiếp trong cùng transaction. Trên PostgreSQL, một trong hai request đồng thời cùng khóa có thể lỗi cho tới khi gọi lại trong transaction mới. Bộ test port xác nhận giao lại tuần tự. T19 cần rà soát trường hợp đồng thời.

## Ghi chú điều phối (Claude Opus)
- Codex **hết credit** (usage limit, mở lại 13:15) ngay sau khi ghi handoff này, nên không gửi được bản tổng kết cuối. Công việc vẫn hoàn tất: Claude đã chạy lại `mvnw test` (PASS), kiểm tra phạm vi file (chỉ trong thư mục service) rồi commit.
