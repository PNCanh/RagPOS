# Handoff 07 (T07): module ragpos-common

- **Trạng thái:** HOÀN THÀNH. `./mvnw -B install` PASS (27 test, 0 lỗi), artifact `com.ragpos:ragpos-common:0.0.1-SNAPSHOT` đã cài vào `~/.m2`.
- **Người thực hiện:** Claude opus subagent, nhánh `merge/conflict-pr11-pr15`. Chưa commit (điều phối viên commit).
- **Phạm vi:** chỉ `services/ragpos-common/**`. Không sửa file nào khác.
- **Căn cứ:** `06-design-service-loop.md` §1 D2–D7 và §6 (shared secret như af5194d, KHÔNG credential map, KHÔNG `@InternalCaller`, kiểm tra session từ xa BẬT).
- **Parent:** `spring-boot-starter-parent 4.1.1` (khớp `services/order-service/pom.xml`), Java 21, jjwt 0.12.6.

## 1. Port nguyên trạng từ af5194d

Đã xoá `services/ragpos-common/target` cũ, rồi `git show af5194d:<path>` cho mọi file: `.gitattributes`, `.gitignore`, `.mvn/wrapper/maven-wrapper.properties`, `mvnw`, `mvnw.cmd`, `pom.xml`, `src/main/**`, `src/test/**`. af5194d không có Dockerfile riêng cho module này.

Không đổi so với af5194d: `pom.xml`, `MoneyMath`, `IdempotencyService`, `IdempotentRequest`, `EventEnvelope`, `OutboxPublisher`, `OutboxRelayScheduler`, `AuthenticatedPrincipal` (giữ nguyên 7 field), `CurrentPrincipal`, `PermissionInterceptor`, `RequirePermission`, `DomainException`, `ApiErrorResponse`, `DomainExceptionSupport`, `MoneyMathTest`, `JwtVerifierTest`.

## 2. Phần đã điều chỉnh

| File | Thay đổi |
|---|---|
| `security/SecurityProperties` | Thêm `enabled`, `include-paths`, `session-check` (enum `LOCAL`/`REMOTE`), `auth-base-url`, `auth-internal-secret`, `session-check-timeout-ms`; hàm `resolveAuthInternalSecret()` |
| `security/JwtVerifier` | Thêm record `VerifiedToken(principal, userAuthVersion, tenantAuthVersion)` và hàm `verifyToken()`, đọc claim `user_auth_version` (thiếu thì 0) và `tenant_auth_version` (có thể null), giống `JjwtTokenProvider` của auth. `verify()` cũ giữ nguyên chữ ký |
| `security/AuthenticationFilter` | Bỏ qua path không khớp `include-paths` (danh sách rỗng = mọi path). Constructor 4 tham số mới nhận `RemoteSessionVerifier` (null = chỉ kiểm tra cục bộ); constructor 3 tham số cũ vẫn còn |
| `security/RemoteSessionVerifier` (mới) | `POST {auth-base-url}/internal/auth/verify-session`, header `X-Internal-Secret`, body `{sessionId, userId, tenantId, userAuthVersion, tenantAuthVersion}` (khớp `InternalVerifySessionRequest` của auth trên nhánh này). Chỉ chấp nhận 2xx và `valid=true`. Non-2xx, `valid=false`, timeout hoặc auth không liên lạc được đều trả 401 (fail-closed): `SESSION_REVOKED` / `SESSION_CHECK_FAILED`. Thiếu `auth-base-url` hoặc secret thì ném lỗi lúc khởi động |
| `web/DomainExceptionHandler` (mới) | Luôn bật, chỉ xử lý `DomainException`, `@Order(HIGHEST_PRECEDENCE+100)`. Vì chỉ khớp `DomainException` nên không nuốt exception khác của service |
| `web/GlobalExceptionHandler` | Thêm `@Order(LOWEST_PRECEDENCE)`. Bean chỉ tạo khi opt-in |
| `client/InternalRestClientFactory` | Nếu secret hoặc tên service là null thì gửi chuỗi rỗng (tránh NPE). Phần còn lại như af5194d |
| `outbox/OutboxProperties` | Chỉ sửa javadoc: `enabled` bật cả publisher và relay |
| `autoconfigure/RagposCommonAutoConfiguration` | Viết lại: mọi bean có tiền tố `ragpos`, thêm điều kiện (xem §4), bỏ import trùng lặp. Thêm `after = DataSourceTransactionManagerAutoConfiguration` |

Kiểm tra internal secret: dùng `MessageDigest.isEqual`, so sánh hằng thời gian. Secret rỗng hoặc null thì từ chối mọi `/internal/**` với 401 `INVALID_INTERNAL_TOKEN` (giữ nguyên logic af5194d).

## 3. Bảng cấu hình (các task sau dựa vào bảng này)

| Key | Mặc định | Ý nghĩa |
|---|---|---|
| `ragpos.security.enabled` | `false` | Bật filter, `JwtVerifier`, `PermissionInterceptor`, `RemoteSessionVerifier`. Khi `false` service khởi động được mà không cần `JWT_SECRET` |
| `ragpos.security.include-paths` | `[]` (= mọi path) | Danh sách Ant pattern filter áp dụng. Path ngoài danh sách đi qua nguyên vẹn để cơ chế cũ của service xử lý. Ví dụ inventory: `/api/inventory/return-receipts/**,/internal/inventory/reservations/**` |
| `ragpos.security.public-paths` | `/actuator/**, /error` | Không cần xác thực. Lưu ý: nếu ghi đè thì phải liệt kê lại cả mặc định (ví dụ thêm `/v3/api-docs/**`, `/swagger-ui/**` khi bật filter cho mọi path) |
| `ragpos.security.jwt-secret` | (không có) | HS256, ít nhất 32 byte, env `JWT_SECRET`. Bắt buộc khi `enabled=true` (thiếu thì lỗi khởi động) |
| `ragpos.security.jwt-issuer` | `ragpos-auth` | Claim `iss` bắt buộc, env `JWT_ISSUER` |
| `ragpos.security.access-token-cookie` | `ragpos_access_token` | Cookie chứa access token (ngoài header `Authorization: Bearer`) |
| `ragpos.security.internal-secret` | `""` | Secret dùng chung, header `X-Internal-Token`, env `INTERNAL_AUTH_SECRET`. Rỗng thì mọi `/internal/**` (trong include-paths) bị 401 |
| `ragpos.security.session-check` | `remote` | `remote`: sau khi kiểm JWT cục bộ, gọi auth `verify-session`. `local`: chỉ kiểm JWT cục bộ (dùng cho test) |
| `ragpos.security.auth-base-url` | (không có) | Ví dụ `http://authentication-service:8081`. Bắt buộc khi `enabled=true` và `session-check=remote` (thiếu thì lỗi khởi động) |
| `ragpos.security.auth-internal-secret` | (rỗng → dùng `internal-secret`) | Giá trị header `X-Internal-Secret` gửi tới auth. Auth đọc env `INTERNAL_AUTH_SECRET`, nên thường để trống |
| `ragpos.security.session-check-timeout-ms` | `2000` | Timeout kết nối và đọc khi gọi `verify-session` |
| `ragpos.web.global-exception-handler.enabled` | `false` | Bật `GlobalExceptionHandler` đầy đủ (validation 400, integrity 409, downstream 503, catch-all 500). Bật cho customer và report |
| `ragpos.outbox.enabled` | `false` | Bật `OutboxPublisher` và `OutboxRelayScheduler` (cần `JdbcTemplate` và `PlatformTransactionManager`). Inventory phải giữ `false` |
| `ragpos.outbox.target-url` | (không có) | URL tuyệt đối nhận envelope, ví dụ `http://report-service:8085/internal/events` |
| `ragpos.outbox.source-service` | (không có) | Tên service trong envelope (`sourceService`) |
| `ragpos.outbox.batch-size` | `50` | Số dòng mỗi lượt relay |
| `ragpos.outbox.base-backoff-seconds` / `max-backoff-seconds` | `5` / `300` | Backoff luỹ thừa khi gửi lỗi |
| `ragpos.outbox.poll-interval-ms` | `5000` | Chu kỳ relay |
| `ragpos.client.connect-timeout-ms` / `read-timeout-ms` | `2000` / `5000` | Timeout của `InternalRestClientFactory` |
| `spring.application.name` | `unknown` | Giá trị header `X-Source-Service` do `InternalRestClientFactory` gửi |

Mẫu YAML cho service dùng filter cho mọi path:

```yaml
ragpos:
  security:
    enabled: true
    jwt-secret: ${JWT_SECRET}
    jwt-issuer: ${JWT_ISSUER:ragpos-auth}
    internal-secret: ${INTERNAL_AUTH_SECRET}
    auth-base-url: ${AUTH_SERVICE_URL:http://localhost:8081}
    public-paths: /actuator/**,/error,/v3/api-docs/**,/swagger-ui/**,/swagger-ui.html
```

Test `@SpringBootTest` của service khác: đặt `ragpos.security.session-check=local` (hoặc trỏ `auth-base-url` vào stub) và một `jwt-secret` test dài ít nhất 32 byte.

## 4. Bean và điều kiện tạo

| Bean | Kiểu | Điều kiện |
|---|---|---|
| `ragposDomainExceptionHandler` | `DomainExceptionHandler` | Luôn tạo (`@ConditionalOnMissingBean`) |
| `ragposInternalRestClientFactory` | `InternalRestClientFactory` | Luôn tạo (`@ConditionalOnMissingBean`) |
| (WebMvcConfigurer) | resolver `CurrentPrincipal` | Luôn đăng ký |
| `ragposGlobalExceptionHandler` | `GlobalExceptionHandler` | `ragpos.web.global-exception-handler.enabled=true` |
| `ragposIdempotencyService` | `IdempotencyService` | Có bean `JdbcTemplate` |
| `ragposJwtVerifier` | `JwtVerifier` | `ragpos.security.enabled=true` |
| `ragposRemoteSessionVerifier` | `RemoteSessionVerifier` | `enabled=true` và `session-check=remote` (mặc định) |
| `ragposAuthenticationFilter` | `FilterRegistrationBean<AuthenticationFilter>` | `enabled=true`; order `HIGHEST_PRECEDENCE+10`, `/*` |
| (WebMvcConfigurer) | `PermissionInterceptor` | `enabled=true` |
| `ragposOutboxPublisher` | `OutboxPublisher` | `ragpos.outbox.enabled=true` và có `JdbcTemplate` |
| `ragposOutboxRelayScheduler` | `OutboxRelayScheduler` | `ragpos.outbox.enabled=true`, có `JdbcTemplate` và `PlatformTransactionManager` (kèm `@EnableScheduling`) |

Đã có test chứng minh context nạp được khi service đã có sẵn bean tên `globalExceptionHandler` và `outboxRelayScheduler` (không còn `BeanDefinitionOverrideException`).

## 5. Public API cho các task sau

- `com.ragpos.common.security.AuthenticatedPrincipal`: tham số controller (resolver tự đưa vào). Các hàm `requireTenantId()`, `hasPermission()`, `internal()`, `sourceService()`.
- `com.ragpos.common.security.RequirePermission`: `@RequirePermission({"code", ...})` trên method hoặc class. Lời gọi nội bộ luôn qua.
- `com.ragpos.common.security.CurrentPrincipal.from(request)`: lấy principal trong filter hoặc interceptor.
- `com.ragpos.common.security.AuthenticationFilter`: các hằng `INTERNAL_TOKEN_HEADER` (`X-Internal-Token`), `TENANT_HEADER` (`X-Tenant-Id`), `ACTOR_HEADER` (`X-Actor-User-Id`), `SOURCE_SERVICE_HEADER` (`X-Source-Service`).
- `com.ragpos.common.security.JwtVerifier` (`verify`, `verifyToken`), `RemoteSessionVerifier` (có thể mock bằng `@MockitoBean`).
- `com.ragpos.common.client.InternalRestClientFactory`: `forBaseUrl(url)` tự gửi `X-Internal-Token` và `X-Source-Service`. Mỗi request gắn thêm `InternalRestClientFactory.tenantHeaders(tenantId, actorUserId)` (cặp tên/giá trị cho `X-Tenant-Id`/`X-Actor-User-Id`).
- `com.ragpos.common.web.DomainException`: các factory `badRequest`, `unauthorized`, `forbidden`, `notFound`, `conflict`, `unprocessable`, `serviceUnavailable`. Cùng với `ApiErrorResponse`.
- `com.ragpos.common.idempotency.IdempotencyService` + `IdempotentRequest`: phải chạy trong transaction; dùng bảng `operation_requests`.
- `com.ragpos.common.outbox.OutboxPublisher.publish(tenantId, eventType, schemaVersion, aggregateType, aggregateId, payload)`, `EventEnvelope`. Dùng bảng `outbox_events`.
- `com.ragpos.common.money.MoneyMath`: `money`, `lineAmount`, `prorate`, `quantity`.

Phụ thuộc Maven cho service dùng module:

```xml
<dependency>
  <groupId>com.ragpos</groupId>
  <artifactId>ragpos-common</artifactId>
  <version>0.0.1-SNAPSHOT</version>
</dependency>
```

Phải chạy `./mvnw install` trong `services/ragpos-common` trước khi build service phụ thuộc (CI và Dockerfile cũng vậy, xem T17).

## 6. Kết quả test

`./mvnw -B install` → BUILD SUCCESS, 27 test:
- `MoneyMathTest` (3) và `JwtVerifierTest` (2): giữ nguyên từ af5194d, PASS.
- `AuthenticationFilterTest` (11): path ngoài include-paths được bỏ qua; path thuộc include-paths mà không có token → 401; include-paths rỗng phủ mọi path, trừ public; JWT sai → 401; JWT đúng → principal; session từ xa không hợp lệ → 401 (mock); session hợp lệ nhận đúng auth version; JWT sai thì không gọi auth; internal thiếu hoặc sai secret → 401; đúng secret → principal có tenant/actor/source; secret rỗng → 401.
- `RemoteSessionVerifierTest` (6, stub HTTP thật bằng `com.sun.net.httpserver`): đúng header và body theo hợp đồng auth; `auth-internal-secret` ghi đè secret chung; `valid=false` → 401; trả non-2xx → 401; auth không liên lạc được → 401; thiếu URL hoặc secret → lỗi khởi động.
- `RagposCommonAutoConfigurationTest` (5): mặc định không cần JWT, không có bean bảo mật hay outbox; bật hết mà vẫn chạy cùng bean `globalExceptionHandler`/`outboxRelayScheduler` của service; `session-check=local` thì không có `RemoteSessionVerifier`; `remote` mà thiếu URL thì fail fast; idempotency chỉ cần `JdbcTemplate`.

Máy chạy là JDK 26 với `release 21`.

## 7. Vấn đề còn mở và lưu ý

1. Lỗi internal (thiếu hoặc sai secret) trả **401**, không phải 403, giống af5194d. Không có phân quyền theo service gọi (PM đã chốt bỏ `@InternalCaller`). `X-Source-Service` chỉ do bên gọi tự khai, chỉ dùng để ghi log hoặc audit.
2. Mỗi request JWT trên path được bảo vệ sẽ gọi auth một lần, chưa có cache. Nếu cần giảm tải thì thêm cache TTL ngắn sau.
3. `RemoteSessionVerifier` chỉ xác nhận session. Quyền vẫn lấy từ JWT, không lấy `permissions` mới trong response của auth. Quyền bị thu hồi sẽ có hiệu lực khi auth tăng `user_auth_version` hoặc `tenant_auth_version` và `verify-session` trả `valid=false`.
4. `public-paths` khi ghi đè sẽ thay toàn bộ danh sách mặc định. Service bật filter cho mọi path phải tự thêm đường dẫn Swagger nếu muốn xem Swagger không cần token.
5. `DomainExceptionHandler` có độ ưu tiên cao. Nếu service có advice riêng cũng xử lý `DomainException` (hiện không có) thì handler của ragpos-common thắng.
6. Đường dẫn được so khớp bằng `request.getRequestURI()` (như af5194d), chưa trừ context-path. Các service hiện không dùng context-path.
7. `services/ragpos-common/target/` là output build, đã nằm trong `.gitignore` của module.
