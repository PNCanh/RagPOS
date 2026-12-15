# RagPOS · Đặc tả bổ sung Product và Inventory

**Bản review 14/12/2026 · Chưa phê duyệt thiết kế hoặc triển khai.** Đối chiếu mã nguồn local trên main tại `cdfb204`. Tài liệu này cụ thể hóa SRS cho nhóm Product, Kho và các nhóm tích hợp. Các tiêu chí là kết quả cần kiểm chứng sau này.

## 1. Mục tiêu và phạm vi

Chủ hộ và Quản lý cần khai báo hàng một lần để kho và thu ngân dùng chung mã, đơn vị và giá đúng. Người làm kho cần biết còn bao nhiêu, đã dành cho đơn nào và vì sao số dư thay đổi. Thu ngân cần giữ được cả giỏ trước khi thu tiền. Chủ hộ cần duyệt sai lệch mà vẫn bảo toàn các giao dịch sau khi đếm.

Một tenant là một hộ kinh doanh, dùng **một kho chung**. Cùng người phụ trách FE và BE Product, Inventory. Mỗi service chỉ ghi và đọc trực tiếp database của mình.

| Nguồn có thẩm quyền | Dữ liệu và trách nhiệm |
|---|---|
| Product | Danh mục, mã và mô tả hàng, đơn vị, độ chính xác, giá hiện hành, được bán hay không |
| Inventory | Số dư theo tenant và sản phẩm, ngưỡng, sổ kho, giữ hàng, kiểm kê, quyết định và thực nhận trả |
| Auth | Danh tính, phiên, tenant, vai trò và quyền hiệu lực |
| Sales (Order/POS) | Đơn, dòng, bản chụp thông tin lúc bán, hủy, chấp thuận trả và hạn mức từng dòng, biên nhận bán |
| Payment | Kết quả thu, đóng khả năng thu và hoàn tiền. Sales phối hợp xử lý đơn |
| Reporting | Doanh thu. Sự cố báo cáo không cản trở thao tác kho |

Ngoài phạm vi bản đầu gồm tách kho/chi nhánh, quy đổi thùng–chai, biến thể, danh mục phân cấp, nhiều bảng giá, import Excel, quản lý mua hàng/nhà cung cấp, lô, hạn dùng, FIFO, giá vốn và số dư hàng hỏng riêng. Không mở rộng sang Auth, POS, Payment, Report hay RAG. Chưa chọn công nghệ đồng bộ, khóa, broker, migration hay triển khai.

**Nguồn đọc.** Trong thư mục `docs/` của workspace cha repo có `SE214_Gr9_SRS.md` (§2.2, §3.2 đặc biệt POS02, 06–08, 10–11, toàn bộ §3.3, §4.1, §4.4, §5.3.3, §5.3.7, §5.3.10 và §5.4), `Inventory - Bo sung 2.2.3 va 3.3.md` và `prompts/product-inventory-spec-astra.md` §3–5. Bản bổ sung Inventory cùng hướng với SRS về hai sổ, chênh lệch và trả hàng. Khi có khác biệt, quyết định mới tại prompt §3 được ưu tiên. Các đường dẫn mã nguồn dưới đây tính từ gốc repo.

## 2. Quyết định và khác biệt với SRS

| Trạng thái | Nội dung | Lý do |
|---|---|---|
| Đã chốt | Một kho/hộ, một đơn vị cố định cho nhập, bán, đếm. Cái/chai nguyên, kg/lít cho phép lẻ | So sánh trực tiếp số lượng |
| Đã chốt | Chủ hộ và Quản lý quản lý hàng, giá, danh mục. Kho không sửa Product. SKU tự sinh hoặc nhập riêng, duy nhất trong hộ. Form và xuất Excel | Tách quyền và giảm nhập tay |
| Đã chốt | Ngừng và mở bán lại, giữ lịch sử, vẫn nhập được khi ngừng | Còn hàng thực tế cần quản lý |
| Đã chốt | Tồn đầu tùy chọn, mặc định 0, dương phải nhập có lịch sử và thử lại an toàn | Truy được nguồn tồn |
| Đã chốt | Khóa riêng sản phẩm trong lúc đếm, mở khi gửi. Chỉ Chủ hộ duyệt và cấm tự duyệt | Giữ mốc đếm tin cậy, giảm thời gian dừng bán |
| Đã chốt phía kho | Giữ 10 phút, chưa rõ kết quả thanh toán thì tiếp tục giữ để đối chiếu. Giữ đủ phạm vi INV01–10 qua bốn giai đoạn | Tránh bán lại hàng có thể đã thu tiền |
| Đã chốt P01–P16 | SKU cố định theo hộ, bảo lưu barcode cũ, đơn vị cố định, giá nguyên VND dương chốt lúc giữ thành công, tách quyền nhập tồn đầu, Excel chỉ gồm Product | Xem §5. Quy tắc làm tròn được cụ thể hóa cho bản spec, cần đồng bộ với Order/POS |
| Đã chốt qua 25 câu review | Quy tắc phiên, gia hạn, rút, duyệt và lịch sử theo §6. POS hiển thị trạng thái đếm và cảnh báo giảm | Phân biệt lúc phải chặn giữ với lúc chỉ cảnh báo |
| Đã chốt K01–K18 | Phiếu nhiều sản phẩm, xác nhận toàn bộ, cảnh báo xuất hỏng/thất thoát ngay cho Chủ hộ, bù có giới hạn, quét mã, ngưỡng theo A và lịch sử trong hộ | Xem §6 |
| Đã chốt phía Product/Kho R01–R18 | Giữ và xuất toàn đơn, không gia hạn tay, không thu hay xuất trùng, báo ngay Chủ hộ khi thu muộn sau khi nhả | Xem §7, phân biệt một lần thử thất bại với kết thúc thanh toán |
| Đã chốt phía Product/Kho T01–T15 | Nhận từng phần theo hạn mức Sales, ghi nhãn hàng để riêng, cảnh báo một lần mỗi phiếu có hàng hỏng, báo sai sót cho Chủ hộ và Sales | Tách số thực nhận, số nhập lại kho và số hoàn tiền |
| Cần nhóm xác nhận (XN) | Hợp đồng tích hợp, đồng bộ giá và làm tròn tiền, tần suất đối chiếu với Payment, kênh cảnh báo | Quyết định nghiệp vụ phía kho chưa phải cam kết triển khai của nhóm khác |

| Điểm gốc | Áp dụng khi review |
|---|---|
| §2.2.3, INV04 và bản bổ sung cho đối chiếu giao dịch phát sinh lúc đếm | Thay bằng tạm dừng giao dịch trên sản phẩm đang đếm. Chỉ thời gian chờ duyệt mới tiếp tục bình thường trên sản phẩm đó |
| §3.3 còn mở về số lẻ, thanh toán chưa rõ | Kiểm tra theo đơn vị ở BE. Hết giờ chưa rõ tiền vẫn giữ R, cách phối hợp chờ XN |
| §2.2.3, INV09 nhắc đơn đã hoàn tất nhưng POS08 và §5.4 cần xác nhận xuất trước | Dùng bằng chứng đã thu để yêu cầu xuất, chỉ COMPLETED sau xác nhận xuất |
| §5.3.3 mô tả dữ liệu Product, §4.4 mới có tiêu đề | Bổ sung FR-PROD, quyền, tồn đầu hai bước, Excel và trải nghiệm màn hình §8 |
| INV02, INV03, INV06, INV07 | Bổ sung phiếu nhiều dòng, bù theo giao dịch gốc, cảnh báo Chủ hộ và phạm vi sổ kho. Chốt A < minimum cho ngưỡng từng sản phẩm |

## 3. Bằng chứng hiện trạng

Khảo sát tĩnh bằng đọc và tìm kiếm trực tiếp do không có graph của codebase-memory trong phiên. Không fetch, truy cập cloud, khởi tạo DB, build hoặc chạy test. SQL và nội dung test chỉ cho biết cấu trúc và ý định kiểm tra.

| Vùng | Quan sát và phần còn thiếu |
|---|---|
| Hạ tầng | `README.md`, `docs/database.md`, `infra/postgres/bootstrap.psql` dòng 31–46 và 67–84 tách `product_db` (2 bảng) và `inventory_db` (9 nghiệp vụ + 2 hạ tầng). `compose.local.yaml` nối Inventory tới Postgres local, `compose.yaml` nhận cấu hình môi trường. `services/api-gateway/src/main/resources/application.yaml` có route `/api/inventory/**` tới Inventory. Chưa thấy route hay backend riêng Product trong `services/` |
| Kho | `services/inventory-service/src/main/java/com/ragpos/inventory_service/InventoryController.java` có GET `/status`. `src/main/resources/application.yaml` tắt Flyway mặc định, `db/migration/V1__initial_schema.sql` cũ khác baseline. `src/test/java/com/ragpos/inventory_service/InventoryServiceApplicationTests.java` có `contextLoads`, chưa thể hiện INV01–10 |
| FE | `web/app/(workspace)/inventory/page.tsx` cho owner, manager, stock vào. `web/features/inventory/screen.tsx` dùng `useDemo`, mặc định minimum 10, cộng reserved, có xuất xlsx. `web/features/demo/provider.tsx` giữ state từ dữ liệu mẫu `data.ts`, `web/types/ragpos.ts` gộp stock vào Product. Quyền vào trang không chứng minh quyền API |
| Order | Xem §7. `services/order-service/src/test/java/com/ragpos/order_service/DraftOrderIntegrationTests.java` dùng `@MockitoBean` cho Inventory/Payment, có ca retry giữ, hủy, mất phản hồi thu tiền, xuất lại sau thu và receipt. `adapter/in/web/OrderControllerTests.java` trong cùng cây test kiểm tra quyền. Chưa thấy adapter thật cho hai interface này trong `src/main` |
| Quy ước | `docs/conventions-and-architecture.md` tách page, feature, client và kiểu phản hồi thành công/lỗi. `web/AGENTS.md` yêu cầu xem hướng dẫn Next.js cục bộ trước khi viết code. Bản này dừng ở hành vi |

## 4. Quyền và quy tắc chung

Đối chiếu `services/authentication-service/src/main/java/com/ragpos/authentication_service/`, file `adapter/out/persistence/AuthCatalogSeeder.java` dòng 63–100. **Có** là phạm vi vai trò mặc định vẫn cần quyền hiệu lực. **ĐX** ở cột mã là tên mới cần Auth xác nhận. Dấu – nghĩa là không cấp mặc định. Admin hệ thống không mặc nhiên có bất kỳ quyền nào dưới đây.

| Thao tác | Permission | Chủ hộ | Quản lý | Kho | Bán hàng |
|---|---|---|---|---|---|
| Tra cứu Product quản trị | `product.read` ĐX | Có | Có | – | – |
| Tạo, sửa, giá, trạng thái, danh mục | `product.manage` ĐX | Có | Có | – | – |
| Xuất danh sách sản phẩm | `product.export` ĐX | Có | Có | – | – |
| Xem kho | `inventory.read` | Có | – | Có | – |
| Nhập kể cả tồn đầu dương | `inventory.stock_in` | Có | – | Có | – |
| Xuất thủ công | `inventory.stock_out` | Có | – | Có | – |
| Bù giao dịch nhập/xuất thủ công | OWNER, mã quyền cần phối hợp Auth | Có | – | – | – |
| Đếm và gửi | `inventory.count` | Có | – | Có | – |
| Duyệt/từ chối | `inventory.adjust.approve` và OWNER | Có | – | – | – |
| Đặt/bỏ ngưỡng | `inventory.threshold.manage` và OWNER | Có | – | – | – |
| Sổ kho | `inventory.history.read` | Có | – | Có | – |
| Lịch sử kiểm kê | `inventory.history.read` và phạm vi §6 | Cả hộ | – | Chỉ phiên mình | – |
| Nhận trả | `inventory.return.receive` | Có | – | Có | – |

Kho xem thông tin hàng tối thiểu qua quyền nghiệp vụ kho. Thu ngân tìm hàng qua POS theo quyền bán, không trực tiếp giữ/xuất bằng quyền kho. Chỉ Sales đã xác thực gọi giữ và xuất bán cho đơn đúng hộ. Chỉ Sales và hệ thống xử lý hạn được yêu cầu giải phóng theo §7. `report.export` dành cho báo cáo doanh thu. P16 chỉ xuất dữ liệu Product. Quyền xuất không cấp quyền xem số dư kho.

**G1. Danh tính.** `adapter/in/web/InternalAuthController.java` và `application/service/InternalSessionVerificationService.java` có POST `/internal/auth/verify-session` với sessionId, userId, tenantId, userAuthVersion, tenantAuthVersion. Kiểm tra thu hồi, hạn, phiên bản, trạng thái user/tenant và trả valid, reason, vai trò, quyền hiệu lực. BE kiểm tra từng lần, kể cả retry, xuất file và tra cứu kết quả. Không tin tenant do FE khai. Xác minh service và đối chiếu tenant với từng đối tượng nguồn. Từ chối nếu thiếu quyền, tenant sai hoặc không xác minh được, không tiết lộ dữ liệu hộ khác.

**G2. Số lượng.** S là tồn bán được đã ghi nhận, gồm R đang giữ. A = S − R tại cùng thời điểm. Luôn S ≥ R ≥ 0. Ví dụ còn 8 chai đã giữ 3 thì chỉ xuất tay tối đa 5. A không thay thế kiểm tra trạng thái bán. Nhập, xuất, giữ, thực nhận phải dương. Đếm, ngưỡng và từng phần trả có thể bằng 0. BE kiểm tra đơn vị, độ chính xác và giới hạn trước khi lưu, không làm tròn ngầm.

**G3. Chống lặp.** Mỗi lệnh có `request_key` ổn định theo tenant và loại thao tác. So nội dung chuẩn hóa cùng danh tính đã xác minh. Cùng khóa và nội dung trả kết quả cũ, khác thì báo xung đột. Đang xử lý hoặc mất phản hồi thì tra cứu hoặc gửi lại đúng khóa, chưa tạo lệnh mới. Khi đã từ chối dứt điểm, thao tác sửa hoặc thử mới có khóa mới. Dù đổi khóa vẫn kiểm tra trùng nghiệp vụ như xuất cùng dòng hoặc duyệt cùng yêu cầu.

**G4. Nhất quán.** Kiểm tra trên dữ liệu hiện hành ngay khi ghi, kể cả nhiều người thao tác đồng thời. Trong từng service, cập nhật trạng thái, số dư liên quan, lịch sử, kết quả lệnh và sự kiện cần phát nếu có cùng thành công hoặc cùng thất bại. Mỗi thay đổi truy được mã, hộ, đối tượng, người/service, thời điểm, trước/sau, lý do và tham chiếu liên quan. Sổ S ghi cả S/R trước và sau, sổ R ghi riêng biến động giữ theo đơn. Không sửa/xóa lịch sử xác nhận. Sửa sai qua nghiệp vụ có quyền và tham chiếu bản cũ. Không giả định giao dịch chung giữa các service.

## 5. Yêu cầu Product

Các lựa chọn A từ P01 đến P16 đã được chốt trong buổi review Product, kèm bổ sung về mã cũ, làm tròn và mốc giá. Mỗi dòng FR áp dụng G1–G4 và ma trận §4. Cột cuối là tiêu chí nghiệm thu tối thiểu. **P** là Chủ hộ hoặc Quản lý có quyền quản lý Product. Các giới hạn độ dài dưới đây bám SQL hiện có.

| Mã và tác nhân | Điều kiện, đầu vào → thao tác và kết quả | Lỗi, xung đột và nghiệm thu |
|---|---|---|
| FR-PROD01 · Tạo · P | Nhập tên bắt buộc tối đa 200 ký tự, mã theo PROD02, đơn vị, giá, danh mục tùy chọn và tồn đầu theo PROD06. Xác nhận tạo, trả product_id ổn định, SKU và trạng thái ACTIVE | Tên trắng, danh mục sai hộ hoặc dữ liệu sai thì không tạo. Gửi lại sau mất phản hồi phải nhận cùng ID kể cả khi để trống SKU |
| FR-PROD02 · SKU và barcode · P | Khi tạo, nhập SKU tối đa 60 ký tự hoặc để BE sinh theo hộ. Barcode tùy chọn tối đa 80 ký tự. Áp dụng P01–P05 bên dưới | Chặn trùng trong hộ, kể cả mã đã bảo lưu. Khi tạo đồng thời cùng mã chỉ một sản phẩm được nhận mã. Nhiều sản phẩm không barcode hợp lệ |
| FR-PROD03 · Đơn vị và giá · P | Chọn một đơn vị trong danh sách P06–P08. Giá bán cho một đơn vị là số nguyên VND lớn hơn 0 (P09, P10), trong giới hạn NUMERIC(18,2) | Chặn đơn vị khác, sai scale, đơn giá 0, âm, lẻ đồng hoặc vượt giới hạn. Đổi giá không sửa giá đã chốt theo P15 |
| FR-PROD04 · Sửa và vòng đời · P | Chọn ID hiện có, sửa tên, barcode, danh mục, giá hoặc chuyển ACTIVE ↔ DISCONTINUED. Giữ SKU, đơn vị và scale cố định sau tạo. Lưu thay đổi và trả bản mới | ĐX nếu có người sửa trước thì báo tải lại thay vì ghi đè. Chặn barcode trùng. Không xóa. Ngừng bán vẫn tìm lịch sử, nhập và nhận trả được, POS không bán mới. Mở lại cùng ID giữ số dư |
| FR-PROD05 · Danh mục · P | Tạo, đổi tên, ngừng hoặc kích hoạt lại danh mục phẳng theo ID. Tên sau trim dài 1–150, duy nhất trong hộ. P11, P12 cho phép bỏ trống, chỉ gán mới vào danh mục ACTIVE. Dùng ngừng/kích hoạt lại thay cho xóa | Tên trùng hoặc gán chéo hộ bị chặn. Ngừng danh mục giữ liên kết cũ và không tự ngừng bán hàng. Sản phẩm không danh mục vẫn lưu được |
| FR-PROD06 · Tồn ban đầu · P và quyền nhập nếu dương | P13, P14 tách quyền. Quản lý tạo với tồn 0, Chủ hộ hoặc nhân viên kho có quyền nhập có thể nhập sau. Không nhập hoặc 0 thì khởi tạo số dư 0, không sinh phiếu. Dương thì kiểm tra cả hai quyền và số lượng trước khi tạo. Sau tạo dùng INV02 với lý do tồn đầu, trả ID hàng và trạng thái nhập riêng | Không ghi trực tiếp S dương. Thiếu quyền nhập thì chỉ tạo với 0, không âm thầm bỏ lượng đã gửi. Lỗi bước kho giữ ID và cho phục hồi theo luồng dưới. Tối đa một lần nhập đầu cho ID |
| FR-PROD07 · Tìm và xem · người có quyền đọc, POS hoặc kho theo phạm vi | Tìm ID, tên, SKU, barcode, lọc danh mục/trạng thái. Trả danh sách và chi tiết đúng hộ gồm mã, tên, đơn vị, trạng thái, giá khi được phép | Không khớp trả rỗng. POS chỉ cho chọn hàng ACTIVE. Kho tìm được hàng ngừng. Đọc không đổi dữ liệu |
| FR-PROD08 · Excel · người có quyền đọc và xuất | P16 cho Chủ hộ và Quản lý xuất .xlsx toàn bộ kết quả đang lọc qua các trang, gồm SKU, barcode, tên, danh mục, đơn vị, giá, tiền tệ, trạng thái | Trống thì vô hiệu hóa, lỗi cho thử lại, không báo đã xuất khi thất bại. Mã 0012 giữ nguyên, chuỗi người dùng không thành công thức. Không xuất chéo hộ, không có import |

### Mã và đơn vị

- **P01, P02, P03.** Mỗi hộ có dãy SKU riêng bắt đầu từ `SP000001`, `SP000002`… Bỏ khoảng trắng hai đầu và viết hoa trước khi so trùng. Để trống sau chuẩn hóa thì tự sinh. Bỏ qua mọi mã đã dùng trong hộ, kể cả mã nhập tay và hàng ngừng bán. Không tái sử dụng SKU cũ, không sửa SKU sau tạo. Retry trả đúng SKU đã cấp. Hai hộ có thể cùng dùng `SP000001`.
- **P04, P05.** Barcode là chuỗi chữ và số, không bắt buộc, giữ số 0 đầu. Bỏ khoảng trắng hai đầu, trống thành NULL. Cho sửa hoặc bỏ và lưu lịch sử. Trong cùng hộ, barcode từng thuộc một sản phẩm không được gán cho sản phẩm khác, kể cả sau khi đổi, bỏ hoặc ngừng bán. Tra cứu bán hàng chỉ dùng barcode hiện hành.
- **P06, P07, P08.** Chọn từ danh sách cố định. Cái, chai, lon, hộp, gói, túi, thùng, bộ dùng số nguyên. Kg và lít tối đa 3 chữ số thập phân. Kiểm tra ở BE trước khi tính tiền hoặc cập nhật tồn. Không cho sửa đơn vị/scale kể cả chưa có giao dịch. Nếu chọn sai, ngừng bán sản phẩm cũ và tạo sản phẩm mới, không tự chuyển tồn hoặc lịch sử.

### Tính tiền hàng kg/lít (P07, P09, P10)

**Quy tắc của bản spec.** Người phụ trách đã chốt số lượng tối đa 3 chữ số thập phân và đơn giá nguyên VND dương. Mặc định được chọn để cụ thể hóa yêu cầu làm tròn là `HALF_UP` theo từng dòng trước giảm giá. Quy tắc này cần được nhóm Order/POS áp dụng thống nhất.

1. Dùng số thập phân chính xác để nhân tổng lượng hợp lệ của dòng với đơn giá cho 1 kg hoặc 1 lít. Không làm tròn số lượng và không làm tròn từng lần thêm hàng vào cùng dòng.
2. Làm tròn tích đúng một lần tới đồng gần nhất. Phần lẻ dưới 0,5 đồng làm tròn xuống, từ 0,5 đồng làm tròn lên. Ví dụ 0,125 kg × 12.500 đ/kg = 1.562,5 đ → **1.563 đ**. Kho vẫn giữ và xuất đúng 0,125 kg.
3. Tổng trước giảm giá bằng tổng các dòng đã làm tròn. Sales dùng số tiền dòng đã chốt cho đơn, biên nhận và dữ liệu chuyển tiếp. Không nhân lại theo giá hiện hành hay làm tròn một lần trên tổng tích chưa làm tròn. Phân bổ giảm giá và hoàn tiền thuộc hợp đồng riêng của Sales/Payment.

**Khác biệt với Order hiện tại.** Dưới `services/order-service/src/main/java/com/ragpos/order_service/`, `domain/model/OrderLine.java` nhân chính xác và cho phép đơn giá 0. `application/command/EditDraftOrder.java` dùng `setScale(2, RoundingMode.UNNECESSARY)`, có thể giữ phần lẻ đồng hoặc từ chối tích có hơn hai chữ số lẻ có nghĩa. Trong cây test cùng package, `domain/model/OrderLineTests.java` và `DraftOrderIntegrationTests.java` phản ánh hành vi này. `infra/postgres/sql/05_sales.sql` lưu tiền theo NUMERIC(18,2). Cần phối hợp thay đổi hành vi với Order, chưa xác minh runtime.

### Tồn ban đầu và đơn đang mở

**P13, P14 · Phục hồi PROD06.** Nếu đã tạo hàng nhưng chưa nhập thành công, hiển thị “Chưa hoàn tất nhập tồn ban đầu” và nút thử lại theo quyền ở cả danh sách lẫn chi tiết. Gỡ trạng thái khi Inventory xác nhận thành công. **ĐX cách chống lặp.** Tách khóa tạo và khóa nhập, lưu liên kết với ý định nhập đầu, lượng, người tạo và product_id để phục hồi sau tải trang. Chưa rõ kết quả tạo thì tra khóa tạo trước. Đã có ID thì chỉ xử lý lại bước kho. Chưa rõ kết quả nhập thì giữ nguyên khóa nhập. Nếu đã bị từ chối chắc chắn, cho khắc phục và thử lại với cùng tham chiếu tồn đầu. Chống nhập trùng kể cả khi đổi khóa. Khởi tạo số dư 0 lặp không ghi đè số dư đã có. Chỉ hiện 0 khi kho xác nhận. Không tự xóa sản phẩm khi kho lỗi.

**P15 · Giá được chốt tại thời điểm giữ hàng thành công.** Sales lưu bản chụp đơn giá và tiền dòng ứng với lần giữ đó. Hành vi dưới đây đã chốt phía Product. Cách kiểm tra đồng thời và trao đổi dữ liệu cần phối hợp với Order/POS.

| Thời điểm | Đổi giá | Ngừng bán |
|---|---|---|
| Đơn nháp hoặc chưa giữ thành công | Cập nhật giá mới, tính lại và yêu cầu xác nhận trước khi giữ. Nếu thay đổi trong lúc xác nhận, không chốt giá cũ hoặc tự áp giá chưa được khách xác nhận | Chặn giữ, yêu cầu bỏ hoặc thay sản phẩm |
| Đã giữ hợp lệ | Giữ nguyên giá đã chốt, kể cả retry bị mất phản hồi | Tiếp tục thanh toán theo đơn đã giữ, không thêm dòng hoặc tăng lượng trên phần giữ đó |
| Đã thu hoặc hoàn thành | Giữ nguyên bản chụp | Tiếp tục xuất nếu chưa xuất, giữ nguyên lịch sử nếu đã hoàn thành |
| Đã giải phóng và muốn giữ mới | Kiểm tra và xác nhận lại giá hiện hành | Chặn giữ mới nếu vẫn ngừng bán |

## 6. Yêu cầu Inventory

**K** là Chủ hộ hoặc Nhân viên kho có đúng permission từng dòng. **C** là Chủ hộ có quyền tương ứng. Sales là service, không phải người thao tác trực tiếp. Mọi lệnh chịu G1–G4 và quy tắc phiên bên dưới.

| Mã và tác nhân | Điều kiện, đầu vào → thao tác và kết quả | Lỗi, xung đột và nghiệm thu |
|---|---|---|
| FR-INV01 · Tra tồn · K | Tìm mã, SKU, tên hoặc barcode, lọc dưới ngưỡng. Ghép hàng cùng hộ với S, R, A, đơn vị, minimum và chuyển lịch sử theo quyền | Không ghi kho. Không có kết quả thì rỗng, nguồn lỗi thì báo chưa tải được. S=20, R=6 trả A=14, lọc ra khi minimum=15 |
| FR-INV02 · Nhập · K | Phiếu nhiều dòng theo K01–K05. Hàng hợp lệ kể cả ngừng bán, số thực nhận, lý do, nguồn/ghi chú tùy chọn. Xem lại rồi xác nhận STOCK_IN, trả mã và số dư trước/sau | Chưa xác nhận, sai đơn vị hoặc đang đếm thì không tăng. S=10, R=3 nhập 5 → 15, 3, A=12 đúng một lần |
| FR-INV03 · Xuất ngoài bán · K | Phiếu nhiều dòng theo K06–K09, báo ngay Chủ hộ khi xuất hỏng hoặc thất thoát. Chọn hàng, lượng ≤ A, lý do bắt buộc như hỏng hoặc mất, ghi chú tùy chọn. Xác nhận STOCK_OUT trả mã, giảm S, giữ R | Chặn thiếu lý do, vượt A, đang đếm hoặc dùng để xuất lại đơn đã SALE_OUT. S=8, R=3 xuất 5 còn S=3, xuất 6 bị từ chối |
| FR-INV04 · Đếm và gửi · K | Theo vòng đời §6, lưu count_id và Δ = thực đếm − S tại mốc. Nếu lệch, tạo PENDING trừ trường hợp Chủ hộ thiếu người duyệt khác | Chặn phiên trùng, mốc sai hoặc hết hạn. Gửi thành công mở khóa ngay, S/R không đổi. Δ=0 vẫn lưu, không tạo yêu cầu |
| FR-INV05 · Xử lý chênh lệch · C hoặc người gửi | Chủ hộ duyệt từng yêu cầu hoặc từ chối. Người gửi có thể rút khi còn PENDING. Lưu kết quả, người và thời điểm | Cấm tự duyệt, sửa Δ và đảo quyết định. Chỉ APPROVED thay đổi S. Nếu S+Δ < R thì giữ PENDING |
| FR-INV06 · Ngưỡng · C | Chọn hàng, đặt số không âm đúng đơn vị hoặc bỏ về NULL. Lưu giá trị, người, thời điểm, cập nhật danh sách | Âm, sai scale thì từ chối. Không đổi S/R. Chỉ cảnh báo trên màn hình khi A < minimum, không cảnh báo nếu bằng, chưa đặt hoặc ngưỡng 0 |
| FR-INV07 · Lịch sử · K | Lọc theo thời gian, sản phẩm, loại, tác nhân, đơn hoặc mã tham chiếu. Mở chi tiết từng giao dịch, phân biệt hai sổ, liên kết kiểm kê, duyệt và tiếp nhận kể cả hỏng | Báo lỗi khoảng ngày sai. Chặn sửa/xóa. Không có dòng thì trả rỗng. Tìm theo đơn thấy giữ và SALE_OUT riêng, xem chi tiết điều chỉnh theo phạm vi lịch sử kiểm kê §6 |
| FR-INV08 · Giữ và giải phóng · Sales và hệ thống xử lý hạn | Khi xác nhận sang thanh toán, giữ toàn đơn đủ A, được bán, không đang đếm. Tăng R từng dòng, trả mã giữ và hạn 10 phút. Chỉ nhả khi đã kết thúc khả năng thu và xác minh chưa thu | Chặn giữ chồng, trả mọi dòng lỗi, không giữ một phần. Retry không dời hạn. Một lần thanh toán thất bại không tự nhả. Giữ/nhả chỉ ghi lịch sử R, không tạo RETURN_IN |
| FR-INV09 · Xuất bán · Sales | Đã xác minh thu, phần giữ còn khớp toàn đơn. Xuất toàn đơn hoặc không dòng nào. Giảm S và R cùng lượng từng dòng, ghi COMMIT và SALE_OUT, trả mã thao tác xuất cùng tham chiếu từng dòng | Đơn nháp, thiếu xác nhận tiền, sai dòng hoặc đã nhả thì không xuất. Đã thu mà lệch phải đối chiếu. S=10, R=3 xuất 3 → 7, 0, A vẫn 7, gửi lặp trả cùng kết quả |
| FR-INV10 · Nhận trả · K và Sales | Sales chấp thuận và có SALE_OUT gốc. Chọn dòng, nhập lượng thực nhận và lượng hỏng. BE tính phần bán được. Xác nhận toàn phiếu, trả mã và chi tiết cho Sales. Chỉ phần bán được tạo RETURN_IN tăng S, R không đổi | Sai liên kết, đang đếm, chưa phân loại hoặc vượt hạn mức thì không ghi phiếu. Nhận 2 gồm 1 hỏng tăng S đúng 1, không STOCK_OUT. Hoàn tiền riêng không đổi tồn |

### Nhập, xuất, tra cứu và lịch sử · K01–K18 đã chốt

#### Phiếu nhập và xuất thủ công

- **K01, K06 · Cấu trúc phiếu.** Một phiếu nhập hoặc xuất có một hoặc nhiều sản phẩm cùng hộ. Mỗi product_id chỉ xuất hiện một dòng trên phiếu. Chọn lại hàng đã có thì thao tác trên dòng hiện tại. BE từ chối phiếu rỗng hoặc có dòng trùng. Mỗi dòng hợp lệ sinh một giao dịch cùng chiều với phiếu, truy được bằng mã phiếu chung.
- **K02, K03 · Xác nhận.** Không lưu nháp trên hệ thống. Cảnh báo trước khi rời form đang nhập. Giữ nội dung khi gặp lỗi dữ liệu hoặc lỗi mạng. Trước khi xác nhận, hiển thị từng sản phẩm, đơn vị, số lượng, lý do và tồn dự kiến. Kiểm tra lại toàn bộ phiếu khi ghi. Chỉ một dòng sai, đang kiểm kê hoặc không đủ khả dụng thì chỉ rõ dòng lỗi, cho sửa hoặc bỏ dòng, không ghi bất kỳ biến động nào. Nếu chưa rõ kết quả, tra cứu hoặc thử lại cả phiếu theo G3 trước khi sửa. Thành công trả mã phiếu, mã giao dịch và số dư trước/sau từng dòng.
- **K04, K05 · Nhập.** Bắt buộc sản phẩm, số thực nhận và lý do. Nguồn nhập dạng văn bản và ghi chú tùy chọn. Chọn “Nhập hàng mới”, “Nhập bổ sung”, “Nhận hàng được tặng” hoặc “Khác”. Chọn “Khác” phải mô tả. Hệ thống tự ghi mã phiếu, người và thời điểm cho cả nhập và xuất. “Tồn ban đầu” do PROD06 tự gán. Hàng khách trả qua INV10.
- **K07, K08 · Xuất.** Người có quyền xác nhận trực tiếp, không chờ duyệt. Lý do gồm hàng hư hỏng, hàng hết hạn sử dụng, hàng thất thoát, sử dụng nội bộ, biếu tặng, trả hàng cho nhà cung cấp và “Khác” kèm mô tả bắt buộc. Không dùng xuất tay thay cho kiểm kê, xuất bán hoặc trừ lại hàng hỏng đã tính vào chênh lệch kiểm kê.
- **K08 · Cảnh báo Chủ hộ.** Ngay khi phiếu xuất hư hỏng hoặc thất thoát được ghi thành công, hệ thống phải phát cảnh báo cho Chủ hộ đúng hộ. Không chờ Chủ hộ mở lịch sử hoặc làm mới danh sách. Phiếu thất bại không phát cảnh báo, gửi lại phiếu không tạo cảnh báo trùng. Lỗi chuyển cảnh báo phải được xử lý lại độc lập, không xuất hàng lần nữa. ĐX hiển thị mã phiếu, người xuất, thời điểm, lý do và các dòng liên quan kèm số lượng, đơn vị. Kênh nhận và cách xử lý khi Chủ hộ ngoại tuyến chưa chốt.
- **K09 · Tồn thay đổi.** Khi xác nhận, nếu mọi dòng vẫn hợp lệ và đủ A mới nhất thì xuất ngay, hiển thị số dư thực tế. Nếu thiếu, trả số khả dụng mới từng dòng lỗi, không tự giảm lượng yêu cầu. Hàng hỏng thuộc phần đang giữ phải đối chiếu với đơn liên quan trước khi xuất bỏ, không tự nhả hàng.

#### Sửa sai bằng giao dịch bù (K10, K11)

Chỉ Chủ hộ được bù giao dịch nhập hoặc xuất thủ công đã xác nhận. Chọn giao dịch gốc trong lịch sử, nhập lượng cần bù và lý do, kiểm tra số dư dự kiến rồi xác nhận. Giữ nguyên phiếu và giao dịch cũ. Ghi biến động ngược chiều trên đúng hộ, sản phẩm và đơn vị, kèm tham chiếu giao dịch gốc, người, thời điểm và số dư trước/sau. Không bù giao dịch bù, xuất bán, nhận trả hay điều chỉnh kiểm kê qua chức năng này.

- Kiểm tra theo **từng giao dịch dòng gốc**, không dùng tổng số lượng của cả phiếu. Lượng bù phải dương, đúng scale và không vượt trị tuyệt đối lượng gốc sau khi trừ phần đã bù. Không cho bù trùng cùng sai sót, kể cả khi đổi khóa hoặc thao tác đồng thời. Retry cùng lệnh trả lại kết quả cũ. ĐX bản đầu chỉ cho một lần bù thành công trên mỗi dòng gốc để tránh bù lặp một phần, chờ xác nhận nếu cần nhiều đợt.
- Bù nhập làm giảm S tối đa bằng A hiện tại. Bù xuất làm tăng S. Cả hai giữ nguyên R và bị chặn khi đang đếm. Ví dụ nhập nhầm 100 thay vì 10 thì bù −90. Nếu nhập thiếu, phần thiếu là lượng nhập bổ sung, không phải bù ngược chiều.

#### Tra cứu, quét mã và ngưỡng

- **K12, K13.** Mặc định hiện mọi sản phẩm đang bán và sản phẩm ngừng bán còn S > 0, kể cả khi đã giữ hết. Tìm kiếm hoặc chọn lọc phù hợp vẫn thấy hàng ngừng bán có S = 0. Tải khi mở trang, sau thao tác thành công và khi bấm “Làm mới”. Hiện thời điểm cập nhật thành công gần nhất, không tự làm mới định kỳ. Quy tắc này không trì hoãn cảnh báo K08.
- **K14.** Hỗ trợ máy quét như bàn phím, tra theo barcode hiện hành. Trong phiếu nhập/xuất, mỗi lượt quét hàng đơn vị nguyên thêm 1 vào dòng hiện có hoặc tạo dòng với lượng 1. Với kg/lít, quét chỉ chọn dòng và đưa con trỏ vào ô số lượng để người dùng nhập tay. Quét lại không tự cộng 1, không xóa số đã nhập và không tạo dòng mới. Không tìm thấy mã thì báo lỗi, không đổi phiếu. Quét ở màn hình tra cứu không sửa số lượng.
- **K15, K16, K17.** Chỉ Chủ hộ đặt hoặc bỏ ngưỡng riêng từng sản phẩm theo đơn vị và scale. Mặc định NULL, cho phép 0. Không có ngưỡng chung toàn hộ. Cảnh báo dưới ngưỡng khi minimum khác NULL và A < minimum. Hiện trên danh sách và chi tiết, có bộ lọc dưới ngưỡng, không gửi email hay thông báo đẩy cho ngưỡng. Điều này độc lập với cảnh báo xuất hỏng/thất thoát ở K08.

| Điều kiện theo thứ tự | Trạng thái hiển thị |
|---|---|
| S = 0 | Hết hàng |
| S > 0 và A = 0 | Đã giữ hết |
| A > 0 và A < minimum đã đặt | Sắp hết hàng |
| A > 0 và ngưỡng chưa đặt hoặc A ≥ minimum | Bình thường, ghi “Chưa đặt” nếu ngưỡng NULL |

Bộ lọc “Dưới ngưỡng” có thể gồm cả hàng hết và đã giữ hết khi minimum > 0. Nếu minimum bằng 0 hoặc NULL, vẫn hiển thị đúng trạng thái nhưng không cảnh báo dưới ngưỡng.

#### Lịch sử kho (K18)

Chủ hộ và nhân viên kho có quyền đọc sổ xem toàn bộ giao dịch trong hộ, kể cả của đồng nghiệp và service. Tra theo khoảng thời gian, sản phẩm, loại, người thực hiện, mã phiếu hoặc mã đơn. ĐX hai tab “Biến động tồn kho” (nhập, xuất, bán, nhận trả, điều chỉnh, bù) và “Lịch sử giữ hàng” (giữ, giải phóng, hết hạn, chuyển thành xuất bán, đối chiếu). Cho truy ngược giữa giao dịch bù và bản gốc.

Nhân viên thấy biến động ADJUSTMENT của đồng nghiệp nhưng chỉ được mở phiên kiểm kê và yêu cầu điều chỉnh của mình. Áp dụng cả khi truy vấn trực tiếp, tìm kiếm hoặc đi từ liên kết. Chủ hộ xem toàn bộ trong hộ. Không ai được sửa hoặc xóa lịch sử đã xác nhận.

### Phiên đếm và điều chỉnh · 25 quyết định đã chốt

Nguồn bổ sung là buổi review kiểm kê ngày 13/12/2026. Số trong ngoặc dẫn tới câu review. Tên trạng thái là ký hiệu nghiệp vụ. Việc tạm dừng giao dịch không đòi hỏi giữ transaction hoặc DB lock trong lúc con người đếm hàng.

#### Mở và quản lý phiên

| Quyết định | Hành vi bắt buộc |
|---|---|
| Phạm vi (1, 10, 11) | Một phiên cho một sản phẩm. Mỗi người chỉ có một phiên đang mở, mỗi sản phẩm trong hộ chỉ có một người đếm. Nhiều người có thể đếm các sản phẩm khác nhau. Nếu đã có phiên, hiện “Tiếp tục kiểm kê”. Sau khi gửi, hiện “Kiểm kê sản phẩm tiếp theo” và kiểm tra lại điều kiện mở |
| Điều kiện mở (1, 4) | Chặn nếu còn reservation ACTIVE kể cả đang đối chiếu tiền, phiên khác hoặc yêu cầu PENDING trên cùng sản phẩm. Nếu giữ và mở phiên đồng thời, chỉ một bên được thành công. Không hủy đơn để bắt đầu đếm |
| Thời hạn (2, 7) | Ban đầu 15 phút. Người mở phiên có thể bấm gia hạn trước hạn hiện tại, mỗi lần cộng 10 phút vào hạn, tối đa 2 lần, tức tối đa 35 phút từ lúc mở. Gửi lặp cùng lệnh không tiêu thêm lượt. Đến hạn thì EXPIRED, tự mở khóa và từ chối gửi hoặc gia hạn muộn |
| Quay lại (6) | Đóng trang hoặc mất mạng không tự hủy. Chỉ người mở được tiếp tục trước hạn còn hiệu lực. Không đặt lại đồng hồ, chưa tự lưu số nhập dở. Quá hạn phải mở phiên mới và đếm lại |
| Hủy (3) | Người mở hoặc Chủ hộ được hủy phiên đang hoạt động. Chủ hộ hủy phiên người khác phải nhập lý do. CANCELLED mở khóa ngay. Cả CANCELLED và EXPIRED đều lưu lịch sử, không tạo kết quả, yêu cầu hay biến động tồn |
| Giao dịch và hàng mới (22, 23) | Trong phiên, chặn nhập, xuất, điều chỉnh, nhận trả và giữ mới đúng sản phẩm. Không chặn đọc hoặc giải phóng hợp lệ. Để riêng hàng mới, không tính vào số đếm, nhập sau khi kết thúc. Nếu cần nhập ngay, hủy phiên đúng quyền trước. Sản phẩm khác vẫn giao dịch |
| POS (22) | Vẫn hiện hàng với nhãn “Đang kiểm kê” và thời gian còn lại theo hạn mới nhất. Không cho thêm vào giỏ. Giữ nguyên dòng trong nháp nhưng chặn xác nhận giữ hàng cho đơn còn dòng đó. Khi hết khóa, kiểm tra lại trước khi giữ |

#### Ghi kết quả và mở lại giao dịch

- **Đối chiếu (8, 9, 19).** Chốt S, thời điểm và phiên bản lúc mở. Trong bước đếm chỉ hiện S tại mốc và Δ sau khi nhập số thực đếm hợp lệ. Cho sửa và tính lại trước khi gửi. Nếu lệch, bắt buộc chọn lý do, cho phép “Chưa xác định nguyên nhân”. Chọn “Khác” phải nhập mô tả không trắng. Chỉ dùng lý do và ghi chú văn bản, chưa đính kèm ảnh.
- **Hàng hỏng (20).** Chỉ đếm hàng còn bán được. Có 100 chai trong đó 5 hỏng thì ghi 95, nếu S=100 gửi Δ=−5 với lý do “Hàng hư hỏng”. Không xuất STOCK_OUT thêm cho cùng tổn thất. Hàng hỏng phát hiện ngoài kiểm kê vẫn theo INV03.
- **Gửi (5, 24).** Kiểm tra người mở, mốc và hạn tại thời điểm ghi. Lưu kết quả, tạo yêu cầu nếu đủ điều kiện và kết thúc phiên COMPLETED cùng lần ghi, mở khóa ngay, không đổi S/R. Lỗi nhập liệu cho sửa khi còn hạn. Mất phản hồi tra lại theo G3. Nếu Δ=0, không cần lý do, tự hoàn thành, không cần duyệt, không sinh yêu cầu hay giao dịch.
- **Lệch nhưng thiếu người duyệt (5).** Bình thường Δ khác 0 tạo PENDING. Nếu người đếm là Chủ hộ và không có Chủ hộ khác đủ quyền duyệt, cho lưu kết quả và kết thúc phiên nhưng chặn gửi yêu cầu. Hiển thị rõ đã lưu, chưa điều chỉnh. Khi cần điều chỉnh, nhân viên kho phải tự đếm và gửi để Chủ hộ duyệt. Hộ chỉ có một người không thể tự điều chỉnh qua luồng này.
- **Cảnh báo (21).** Trong lúc chờ duyệt, nhập, xuất và bán bình thường. Nếu Δ < 0, Inventory và POS cảnh báo tồn có thể thấp hơn số ghi nhận, không chặn giao dịch, không trừ trước Δ, vẫn tính A = S − R. Gỡ cảnh báo khi duyệt, từ chối hoặc rút. Rủi ro bán vượt số thực còn tồn tại cho tới khi xử lý.

#### Quyết định trên từng yêu cầu

| Trạng thái | Điều kiện và kết quả |
|---|---|
| PENDING (12, 14, 18) | Không tự hết hạn. Hiện thời gian chờ từ lúc gửi và đánh dấu nổi bật khi quá 3 ngày. Chủ hộ xem người gửi, mốc, S tại mốc, số đếm, Δ, lý do, S/R mới nhất và S dự kiến. Chỉ duyệt hoặc từ chối từng yêu cầu, không sửa dữ liệu đã gửi. Nút “Duyệt và xem yêu cầu tiếp theo” chỉ chuyển sau khi duyệt thành công |
| APPROVED (15, 18) | Chỉ Chủ hộ khác người gửi. Tự cộng Δ vào S mới nhất dù số dư thay đổi sau khi mở chi tiết, không yêu cầu xác nhận lại. Hiện kết quả thực tế. Nếu S + Δ < R, báo xung đột, giữ PENDING và không ghi biến động. Nếu hợp lệ, ghi đúng một ADJUSTMENT |
| REJECTED (13) | Chủ hộ bắt buộc nhập lý do. Không đổi tồn. Nhân viên có thể chọn “Kiểm kê lại” từ chi tiết yêu cầu bị từ chối của mình, không bắt buộc. Kết quả mới phải tham chiếu yêu cầu bị thay thế |
| WITHDRAWN (4) | Chỉ người gửi được rút khi còn PENDING và phải ghi lý do. Không đổi tồn, không xóa yêu cầu. Khi rút để đếm lại, chỉ mở phiên mới sau khi rút thành công. Kết quả mới phải tham chiếu kết quả hoặc yêu cầu cũ, kể cả khi đếm lại khớp |

Ba trạng thái sau PENDING đều là trạng thái cuối. Khi rút và duyệt/từ chối đồng thời, chỉ chuyển trạng thái một lần. Nếu Chủ hộ đã xử lý trước, không cho rút. Nếu rút trước, không còn quyền quyết định trên yêu cầu đó. Mọi lần đếm lại đều phải thỏa điều kiện mở phiên.

#### Lịch sử và phân quyền (16, 17, 25)

Lưu mọi phiên, kể cả hoàn thành, hủy và hết hạn, cùng sản phẩm, người đếm, mốc mở/kết thúc, số lần gia hạn, trạng thái, người hủy và lý do nếu có. Chủ hộ xem toàn bộ trong hộ. Nhân viên chỉ xem phiên và kết quả xử lý của mình. BE áp dụng cả khi lọc, mở bằng ID hoặc đi từ sổ giao dịch. Quyền đọc sổ kho không mở rộng quyền xem chi tiết phiên của người khác.

Cho lọc yêu cầu theo trạng thái, xem người và thời điểm xử lý, lý do rút/từ chối, liên kết kiểm kê lại khi phù hợp. Kết quả hiển thị trong lịch sử, chưa có hệ thống thông báo riêng. Cảnh báo trên danh sách kho và POS không tiết lộ chi tiết phiên.

### Tiếp nhận hàng trả · FR-INV10 · T01–T15

#### Điều kiện và thao tác tại kho

- **T01, T02.** Chủ hộ và nhân viên kho có `inventory.return.receive` tra danh sách yêu cầu chờ nhận hoặc đã nhận một phần trong hộ. Tìm theo mã trả, mã đơn gốc, SKU hoặc tên. Thu ngân không có quyền xác nhận nhận hàng chỉ nhờ quyền bán.
- **T03, T12.** Hàng chưa được Sales duyệt hoặc chưa rõ tình trạng phải **để riêng và ghi nhãn** theo nguyên nhân chờ. Nếu có cả hai nguyên nhân, chỉ tiếp nhận sau khi giải quyết cả hai. Không tính phần chờ vào phiếu, hạn mức đã dùng, tồn bán được hay số thực đếm khi kiểm kê. Có thể nhận trước phần đã duyệt và phân loại rõ. Đây là thao tác bảo quản tại cửa hàng, chưa yêu cầu quản lý số dư hàng chờ hoặc in nhãn từ ứng dụng.
- **T04.** Sau khi Sales chấp thuận, có giao dịch xuất gốc và hàng đã thực nhận, được tiếp nhận cả khi hoàn tiền chưa bắt đầu, đang xử lý hoặc thất bại. Hoàn tiền trước không làm tăng S. Inventory không tự quyết định hoàn tiền.
- **T05, T06.** Một phiếu thuộc một `return_id` và một đơn gốc, có thể gồm nhiều dòng. Mỗi `return_item_id` xuất hiện tối đa một lần trên phiếu. Người nhận chọn các dòng và số lượng thực nhận lần này. Bỏ qua dòng chưa giao. Mỗi đợt nhận tiếp theo có mã phiếu riêng. Hàng ngừng bán vẫn được nhận, không tự mở bán lại.
- **T07, T08.** Không lưu nháp trên hệ thống. Cảnh báo khi rời form chưa xác nhận. Nếu một dòng sai hoặc đang kiểm kê, báo đúng dòng, giữ dữ liệu trên form để sửa hoặc bỏ dòng rồi xác nhận lại. Không tự ghi phần hợp lệ. Khi lỗi mạng, giữ nội dung và tra kết quả theo G3 trước khi sửa hoặc tạo lần nhận khác.

#### Kiểm tra từng dòng và xác nhận toàn phiếu

**T09, T10.** Người dùng nhập số thực nhận dương và lượng hỏng từ 0 đến số thực nhận, đúng đơn vị và scale. FE hiển thị dự kiến, BE tính lại **lượng còn bán được = thực nhận − hỏng**. Có hàng hỏng thì bắt buộc chọn lý do theo dòng gồm hư hỏng vật lý, bao bì hoặc niêm phong không nguyên vẹn, hết hạn sử dụng, không còn bảo đảm chất lượng, hoặc “Khác” kèm mô tả không trắng. Không hỏng thì không cần lý do.

**T13.** Tại thời điểm ghi, kiểm tra lại chấp thuận và liên kết đúng hộ, đơn, dòng bán, sản phẩm, dòng trả và giao dịch `SALE_OUT`. Lượng tối đa nhận thêm của dòng là giá trị nhỏ hơn giữa hai phần còn lại sau đây.

1. Lượng đã xuất của `order_item_id` trừ tổng đã nhận trên mọi yêu cầu trả của dòng bán gốc.
2. Lượng được Sales duyệt của `return_item_id` trừ tổng đã nhận của chính dòng trả đó.

Cả hai tổng tính trên phiếu đã xác nhận, bao gồm hàng hỏng. Kiểm tra cả khi nhiều người xác nhận đồng thời. Nếu vượt, báo giới hạn còn được nhận, không tự cắt số lượng hoặc nâng hạn mức. Nhân viên sửa form theo lượng thực sự tiếp nhận hoặc liên hệ Sales xử lý phần vượt.

Ghi phiếu `CONFIRMED`, các dòng, biến động S và kết quả lệnh cùng giao dịch cục bộ theo G4. Mỗi dòng có phần bán được dương tạo đúng một `RETURN_IN` cho phần đó. Dòng hỏng toàn bộ vẫn được lưu, không tạo giao dịch số lượng 0 hoặc `STOCK_OUT`. R giữ nguyên. Retry trả lại cùng `receipt_id`, không tăng tồn hoặc tiêu hạn mức lần nữa.

#### Cảnh báo, sửa sai và đối chiếu

- **T11.** Khi xác nhận thành công phiếu có ít nhất một dòng hỏng, cảnh báo ngay cho Chủ hộ đúng hộ **một lần cho cả phiếu**. Gộp mã phiếu, đơn gốc, các sản phẩm hỏng, số lượng, đơn vị, lý do, người nhận và thời điểm. Không phát cảnh báo cho phiếu lỗi hoặc không có hàng hỏng. Gửi lại cùng phiếu hay thử chuyển lại cảnh báo không tạo bản trùng. Mỗi phiếu khác có hàng hỏng được cảnh báo riêng.
- **T14.** Phát hiện xác nhận sai phải **báo cả Chủ hộ và Sales**, kể cả khi chỉ sai phân loại. Ghi nhận sự cố, tham chiếu phiếu và dòng gốc, giữ nguyên lịch sử. Nếu lệch tồn thì kiểm kê, dẫn chiếu phiếu gốc và xử lý theo INV04–05. Không bù trực tiếp `RETURN_IN` qua K10. Kiểm kê chỉ sửa số dư kho, không sửa số đã nhận, hạn mức, trạng thái trả hay tiền hoàn. Sales đối chiếu riêng các thông tin này với Inventory và Payment khi cần. Cảnh báo sự cố T14 độc lập với cảnh báo hàng hỏng T11.
- **T15.** Theo dõi riêng tiến độ tiếp nhận và hoàn tiền. Chi tiết từng dòng hiển thị đơn vị, lượng được duyệt, đã nhận, bán được, hỏng, còn được nhận và phiếu liên quan. Tổng hợp theo số dòng đã nhận đủ, không cộng lẫn các đơn vị. Trạng thái dưới đây thuộc yêu cầu trả bên Sales, khác với trạng thái từng phiếu kho.

| Trạng thái tiếp nhận | Điều kiện |
|---|---|
| `NOT_REQUIRED` | Sales xác định không cần nhận hàng. Không lập phiếu kho |
| `PENDING` | Yêu cầu cần nhận hàng nhưng chưa có lượng nào được nhận |
| `PARTIAL` | Đã nhận một phần và còn dòng chưa đủ lượng được duyệt |
| `RECEIVED` | Mọi dòng cần nhận đều đã nhận đủ lượng được duyệt, kể cả phần hỏng |

## 7. Hợp đồng và vòng đời liên module

### Order hiện có và phần cần thống nhất

Đường dẫn dưới `services/order-service/src/main/java/com/ragpos/order_service/`. Interface trong `application/command/ManageOrderLifecycle.java` dòng 61–100 mô tả lời gọi nội bộ Java. Bảng bên phải là **XN**, chưa phải API đã duyệt.

| Hiện có | Dữ liệu và kết quả cần thống nhất |
|---|---|
| `reserve(tenantId, orderId, operationId, items)` trả `Optional<UUID>`, empty là từ chối chắc chắn. `StockItem(productId, quantity)`. `adapter/out/persistence/OrderLifecyclePersistence.java` chỉ chọn product_id, quantity | Sales cung cấp từng order_item_id, product_id, quantity, unit_code và quantity_scale để đối chiếu Product. SQL kho bắt buộc order_item_id và duy nhất sản phẩm trong lần giữ. ĐX Sales chốt một dòng mỗi sản phẩm, từ chối trùng trước giữ. Trả reservation_id, expires_at, trạng thái hoặc lý do và dòng lỗi. UUID hiện tại thiếu hạn |
| `release(tenantId, orderId, reservationId)` trả void sau xác nhận | Cần lý do, kết quả đóng thu an toàn, định danh lệnh lặp và trạng thái cuối có thể tra cứu. ĐX khóa ổn định theo reservation_id và hành động |
| `issue(tenantId, orderId, reservationId, operationId)` trả UUID thao tác kho | Chốt nguồn chứng minh đã trả tiền (payment_id, trạng thái, thời điểm gắn với đơn) và cách khớp dòng đã giữ. Trả stock_operation_id dùng chung và ánh xạ order_item_id → sale_transaction_id để tra cứu/nhận trả. Chưa có dữ liệu này trong chữ ký |
| `Payment.closeUnpaidOrder` trả true khi chưa thu và đã ngăn thu tiếp. `CompleteCashOrder.java` gọi thu nếu chưa paid rồi issue | Cần phân biệt đã thu, đã đóng chưa thu và chưa rõ. false không đủ kết luận đã thu. XN cơ chế tra cứu, đóng mọi đường thu kể cả QR, xử lý thông báo đến muộn |

**ĐX quy ước chung.** Mọi yêu cầu mang ngữ cảnh đã xác minh và định danh nguồn, tenant, order_id khi liên quan. Dùng operationId của Sales làm `request_key` ổn định theo loại lệnh khi có, phân biệt với operation_id do kho trả. Kết quả gồm định danh tương quan, trạng thái và dữ liệu thành công hoặc lỗi có thể xử lý. Sai quyền, đơn vị, thiếu hàng, đang đếm, trùng khóa khác nội dung, trạng thái không khớp phải phân biệt với chưa rõ kết quả. Timeout không được ánh xạ thành empty. Tra theo khóa hoặc ID trong đúng hộ trước khi thử lại theo G3.

| Trao đổi khác (ĐX) | Dữ liệu tối thiểu và khi lỗi |
|---|---|
| Product → Inventory, POS | Tra theo tenant và product_id, trả SKU, tên, đơn vị, scale, trạng thái, giá/tiền tệ và barcode khi cần. Kho chỉ dùng đơn vị đã xác minh. Nếu thiếu thông tin bắt buộc thì dừng thao tác mới, không tự đoán. Khởi tạo số dư theo PROD06 |
| Inventory → POS | A và thời điểm tra theo sản phẩm, để tham khảo. Chỉ kết quả reserve thành công mới bảo đảm đã giữ |
| Inventory → POS khi kiểm kê | Hành vi đã chốt ở §6. ĐX trao đổi trạng thái đang đếm, hạn hiện hành và cờ chờ điều chỉnh giảm theo tenant/product_id. POS cần phản ánh gia hạn và kết thúc phiên. Inventory kiểm tra lại khi giữ dù POS đang hiển thị dữ liệu cũ |
| Sales ↔ Inventory khi trả | Sales cung cấp return_id, return_item_id, order_id, order_item_id, product_id, đơn vị, lượng được duyệt, tình trạng chấp thuận và yêu cầu nhận hàng. Inventory kiểm tra SALE_OUT và trả receipt_id, chi tiết từng dòng thực nhận, bán được, hỏng, lý do và tham chiếu RETURN_IN nếu có. Thiếu nguồn xác minh thì chưa xác nhận. Nếu đã ghi kho nhưng mất phản hồi, tra hoặc gửi lại kết quả theo mã phiếu, Sales chỉ tính mỗi dòng phiếu một lần |
| Sai sót sau xác nhận (T14) | Báo Chủ hộ và Sales kèm phiếu, dòng liên quan và sai lệch. Cần thống nhất cách Sales đối chiếu hạn mức, tiến độ và tiền hoàn mà không sửa phiếu gốc hay nhận hàng lần hai |

### Giữ hàng, thanh toán và xuất bán · R01–R18

Các quy tắc dưới đây đã chốt phía Product/Kho. Cách tích hợp với Order và Payment cần nhóm xác nhận. Các mốc kiểm tra lại ở R15 là đề xuất.

#### Từ đơn nháp đến giữ hàng

- **R01, R02, R03.** Nháp chỉ tra A để cảnh báo. Thu ngân xác nhận chuyển sang thanh toán thì Sales yêu cầu giữ. Inventory kiểm tra toàn bộ dòng cùng lúc ghi. Nếu có lỗi, trả tất cả dòng không hợp lệ kèm số yêu cầu, khả dụng và lý do, giữ nguyên nháp để sửa và không tăng R ở bất kỳ dòng nào. Khi tranh hàng cuối, lần giữ thành công trước được ưu tiên, không theo thời gian tạo nháp. Thành công mới chốt giá theo P15.
- **R05, R06, R09.** ACTIVE ghi RESERVE. Hạn `expires_at` bằng thời điểm giữ thành công cộng 10 phút. POS đếm ngược theo hạn này, cảnh báo khi còn 2 phút. Không gia hạn thủ công. Đóng trang, mất kết nối, mở lại hoặc gửi lặp không hủy giữ và không đặt lại hạn. Khi chưa rõ kết quả giữ, tra cứu cùng lệnh trước khi cho phép sửa hoặc thu tiền.
- **R04.** Không sửa trực tiếp đơn đã giữ. Trước khi giải phóng để sửa, POS cảnh báo “Bạn sẽ mất phần hàng đang giữ. Giá và số lượng còn bán có thể thay đổi khi xác nhận lại.” Nếu thu ngân không tiếp tục thì giữ nguyên đơn và hạn. Nếu đồng ý, Order xác minh chưa thu, đóng khả năng thu cũ rồi yêu cầu nhả. Chỉ sau khi xác nhận nhả thành công mới khôi phục giỏ dưới dạng nháp để sửa và giữ lại. Chưa rõ tiền hoặc kết quả nhả thì chặn sửa. Cách dùng lại mã đơn hay tạo nháp mới cho luồng sửa cần Order xác nhận.
- **R08.** Trong hạn, chỉ được thử thanh toán lại hoặc đổi phương thức khi lần trước **đã thất bại chắc chắn và không còn khả năng thu tiền**. Giữ R và hạn gốc. Không cho hai lần thu có hiệu lực đồng thời. Timeout, mất kết nối và kết quả đang xử lý không phải thất bại. Tra lại lần cũ trước, không khởi tạo lần thu mới. Phân biệt đóng một lần thử với đóng mọi khả năng thu của đơn.

#### Giải phóng, hết hạn và xuất

**R10, R11.** Chỉ Order và hệ thống xử lý hết hạn được yêu cầu nhả. Người có quyền hủy thao tác qua POS. Hủy chủ động đơn đã giữ phải chọn khách đổi ý, thay đổi sản phẩm/số lượng, không thể thanh toán, thu ngân tạo nhầm hoặc “Khác” kèm mô tả. Hết hạn và lỗi hệ thống ghi lý do tự động. Order chuyển lý do cho Inventory lưu cùng lịch sử nhả. Không có quyền ép nhả trực tiếp từ kho.

| Sự kiện | Kết quả nghiệp vụ |
|---|---|
| Hủy hoặc kết thúc để sửa, chắc chắn chưa thu và đã đóng thu an toàn | RELEASED, ghi RELEASE và giảm R một lần. Order chỉ hoàn tất hủy sau xác nhận nhả |
| R07 · Đến hạn, xác minh chưa thu và đã ngăn thu tiếp | EXPIRED, ghi EXPIRE, giảm R một lần, giữ nguyên S và báo Sales kết thúc đơn cũ. Cho tạo đơn nháp mới từ nội dung cũ, kiểm tra lại giá, trạng thái và A trước lần giữ mới |
| Hết hạn nhưng chưa đóng được khả năng thu hoặc chưa rõ tiền | Tiếp tục ACTIVE, đánh dấu `requires_reconciliation`, ghi RECONCILE. Giữ nguyên R và hạn gốc, không cho bắt đầu thu mới. Xử lý theo R15 |
| Đã xác minh thu thành công khi phần giữ chưa nhả, kể cả sau giờ hết hạn | Không nhả. Sales yêu cầu xuất theo R12–R14, thành công chuyển COMMITTED. Xử lý hạn và xuất đồng thời chỉ có một kết quả hợp lệ, không nhả phần đã xuất |
| R17 · Nhận báo thanh toán thành công muộn sau khi đã nhả | **Cảnh báo ngay cho Chủ hộ đúng hộ** và chuyển Order/Payment đối chiếu, không chờ mốc R15. Không tự khôi phục giữ, giữ mới, xuất kho hoặc lấy hàng đã dành cho đơn khác. Order/Payment xác minh và phối hợp hoàn tiền hoặc phương án giao được chấp thuận riêng. Không tự hoàn tất đơn |

**R12, R13.** Xác nhận tiền → `PAID_PENDING_STOCK` → yêu cầu xuất → xác nhận xuất toàn bộ → `COMPLETED` → cho lấy biên nhận bán. Nếu một dòng không khớp, không xuất bất kỳ dòng nào, giữ nguyên S/R và chuyển đối chiếu. Không sửa lượng để khớp hoặc thay bằng xuất thủ công. Khi thành công, ghi COMMIT và SALE_OUT từng dòng, giảm S và R cùng lượng trong một giao dịch kho. Luồng này bám POS08, §5.4 và phần tiền mặt tại `application/command/CompleteCashOrder.java`, `adapter/out/persistence/CashCheckoutPersistence.java` và `DraftOrderPersistence.java`.

**R14.** Khi đã thu nhưng chưa xác nhận xuất, POS hiện “Đã nhận thanh toán. Đang xác nhận xuất kho. Không yêu cầu khách thanh toán lại.” Order giữ `PAID_PENDING_STOCK`, tự tra cứu và thử lại lỗi tạm thời. Thu ngân được yêu cầu kiểm tra lại. Mọi lần thử xuất dùng **cùng mã thao tác xuất ban đầu**, kể cả sau tải lại hoặc khi kho đã ghi nhưng Sales chưa lưu xong. Trả lại cùng kết quả và tham chiếu nếu đã xuất. Không trừ kho, thu tiền hoặc giải phóng thêm. Lỗi sai dữ liệu cần đối chiếu thay vì lặp yêu cầu sai.

#### Đối chiếu và tra cứu

**R15.** Inventory phát hiện đến hạn và theo dõi phần giữ. Order phối hợp Payment xác minh, định kỳ kiểm tra lại và chuyển người phụ trách khi kéo dài. Đến khi có kết quả xác thực mới xử lý theo bảng trên. Không tự nhả theo thời gian chờ. **Lịch đề xuất, chờ Payment xác nhận** tính từ hạn giữ gốc, không phải cam kết thời gian xử lý.

| Mốc | Hành vi đề xuất nếu chưa rõ |
|---|---|
| Đến hạn | Kiểm tra ngay |
| Trong 5 phút tiếp theo | Kiểm tra mỗi 30 giây |
| Sau 5 phút | Cảnh báo Chủ hộ hoặc người phụ trách đối soát, kèm mã đơn, lý do và lần thử gần nhất. Tiếp tục kiểm tra mỗi 5 phút cho đến khi có kết quả |

**R16, R18.** Chủ hộ xem các đơn chờ đối chiếu trong hộ và yêu cầu kiểm tra lại. Quản lý chưa có quyền đối soát toàn hộ mặc định. Thu ngân chỉ xem và yêu cầu kiểm tra lại đơn đang xử lý trong phạm vi được phép. Không ai tự đánh dấu đã thu hoặc ép nhả khi chưa xác minh.

Từ chi tiết sản phẩm, người có quyền xem kho bấm vào R để xem các phần giữ còn hiệu lực hoặc chờ đối chiếu. Hiển thị mã đơn, lượng, thời điểm giữ, hạn gốc, trạng thái và tổng khớp R tại cùng thời điểm. Không hiện tên, điện thoại khách, số tiền hay chi tiết thanh toán cho nhân viên kho. Không có nút giải phóng hàng.

## 8. Màn hình và thao tác đề xuất

Tận dụng trang Quản lý kho hiện có, tách phần Sản phẩm và Tồn kho theo quyền, mở chi tiết/form ngay trong ngữ cảnh danh sách. Quản lý chỉ có Product không nhận số dư qua dữ liệu nền. Ghép theo tenant và product_id, không ghép bằng tên. Không dùng DemoProvider làm nguồn thật. KPI đếm số mã hàng, số mã dưới ngưỡng hoặc tách theo đơn vị, không cộng chai với kg/lít.

| Vị trí | Trường, thao tác và phản hồi |
|---|---|
| Sản phẩm | Tìm/lọc theo PROD07, xuất Excel theo quyền. Form PROD01–06 hiện SKU tự sinh nếu bỏ trống, đơn vị kèm ví dụ số lẻ, danh mục và quản lý danh mục đơn giản, giá, trạng thái, tồn đầu chỉ khi tạo và có quyền nhập. Xác nhận ngừng/mở lại. Phân biệt kết quả lưu hàng và nhập kho |
| Tồn kho và chi tiết | Tên, SKU, đơn vị, trạng thái bán, S/R/A, ngưỡng hoặc “Chưa đặt”, lọc dưới ngưỡng, thời điểm cập nhật và nút làm mới. Nhập/xuất hiển thị số lượng, lý do, ghi chú, số dư dự kiến trước xác nhận. Chủ hộ đặt hoặc bỏ ngưỡng |
| Phiếu nhập/xuất | Chọn hoặc quét mã, sửa số lượng, loại dòng, chọn lý do, kiểm tra số dư dự kiến. Giữ form khi có lỗi và đánh dấu từng dòng sai. Cảnh báo Chủ hộ theo K08 |
| Kiểm kê và chờ duyệt | Theo §6. Hiện “Tiếp tục kiểm kê”, hạn và lượt gia hạn, thao tác hủy theo quyền. Chỉ hiện S và Δ sau khi nhập số đếm. Lịch sử có lọc trạng thái, lý do xử lý và thao tác rút/đếm lại theo quyền. Danh sách chờ hỗ trợ duyệt từng yêu cầu |
| Đang giữ và thanh toán | Mở chi tiết R theo R18. POS hiển thị hạn, cảnh báo trước khi sửa, trạng thái chờ xuất và nút kiểm tra lại theo quyền. Cảnh báo thu muộn R17 độc lập với lịch R15 |
| Lịch sử và nhận trả | Bộ lọc INV07, bù từ giao dịch gốc theo quyền K10–K11, phân biệt sổ S/R và phiếu hỏng. Danh sách và tiến độ theo T02, T15. Hiển thị hạn mức từng dòng, nhập thực nhận và lượng hỏng, tự tính lượng nhập lại kho, yêu cầu lý do khi có hỏng. Xem lại toàn phiếu trước khi xác nhận. Nhắc để riêng và ghi nhãn hàng chờ |

Mỗi phần có trạng thái đang tải, rỗng, lỗi và thử lại độc lập. Không thay dữ liệu thiếu bằng 0. Gắn lỗi với trường, giữ nội dung đã nhập, thao tác được bằng bàn phím, cảnh báo có chữ. Khi gửi thì chặn bấm lặp. Mất phản hồi theo G3, xung đột thì tải số mới và yêu cầu xác nhận lại, không tự gửi lệnh đã đổi nội dung.

## 9. Truy vết dữ liệu và nghiệm thu

Nguồn SQL dưới `infra/postgres/sql/`. Cột cuối gồm trách nhiệm BE hoặc khoảng trống cần review khi thiết kế. Chú thích SQL không phải ràng buộc tự chạy.

| FR | Bảng và bảo vệ hiện có | BE / thiếu dữ liệu |
|---|---|---|
| PROD01–05, 07–08 | `02_product.sql` có `categories`, `products`, FK cùng tenant, unique tên danh mục, SKU và barcode theo tenant, CHECK trạng thái, scale 0..3, giá ≥ 0 | Unique hiện tại không bảo lưu barcode đã bỏ. Cần truy vết mã đã cấp theo hộ và sản phẩm, bảo vệ dãy SKU khi tạo đồng thời. BE kiểm tra danh sách đơn vị, scale, giá nguyên VND dương, quyền và lọc xuất. modified_by và updated_at không lưu đủ lịch sử thay đổi |
| PROD06, INV01–03, 06 | `04_inventory.sql` có `inventory_balances` khóa tenant/product, A sinh từ S−R, CHECK S≥R≥0, minimum nullable, version. `stock_transactions` kiểm dấu và số trước/sau | BE kiểm scale theo Product, chống ghi đè và nhập đầu trùng. Thiếu liên kết bền vững hai bước, lịch sử ngưỡng và người đặt riêng |
| INV02–03, 07 · K01–K11 | stock_transactions có operation_id và lý do, CHECK loại biến động hiện chỉ gồm STOCK_IN, STOCK_OUT, SALE_OUT, RETURN_IN, ADJUSTMENT | Cần xác định cách nhóm dòng theo phiếu, lưu nguồn nhập, bảo vệ duy nhất sản phẩm trên phiếu, liên kết bù với dòng gốc, chống bù trùng và ghi nhận cảnh báo K08 để chuyển lại khi lỗi. Chưa chốt thay đổi schema hoặc loại giao dịch mới |
| INV04–05, 07 | `stock_counts` sinh delta, unique theo phiên/sản phẩm. `stock_adjustment_requests` có supersedes_id, unique PENDING theo sản phẩm/hộ, CHECK không tự APPROVED | Thiếu dữ liệu vòng đời phiên, gia hạn, hủy, trạng thái WITHDRAWN và truy vết rút. supersedes_id trên yêu cầu chưa đủ khi đếm lại khớp và không có yêu cầu mới. Cần bảo vệ một phiên hoạt động theo người và theo sản phẩm, kiểm tra quyền, hạn và chuyển trạng thái đồng thời |
| INV07–09 | `stock_reservations`, `stock_reservation_items`, `reservation_history`, `stock_transactions`. Một ACTIVE mỗi đơn/hộ, unique SALE_OUT theo dòng, ADJUSTMENT theo yêu cầu | BE đảm bảo toàn đơn, hạn đúng 10 phút, xác thực nguồn tiền, đối chiếu từng dòng, đồng bộ hai sổ, chống sửa lịch sử. Cần xác định nơi lưu liên kết mã xuất với kết quả từng dòng, lần đối soát, người xử lý và cảnh báo thu muộn |
| INV10 | `return_receipts`, `return_receipt_items`, FK ghép tới giao dịch gốc, CHECK tổng hai phần, unique RETURN_IN theo dòng nhận. SQL cho phép DRAFT nhưng T08 không yêu cầu lưu nháp. `05_sales.sql` có `return_requests.stock_return_status` và lượng theo `return_items` | BE kiểm SALE_OUT, hạn mức đồng thời, lý do hỏng và quyền. Cần thống nhất cách lưu lý do với condition_note, chống lặp cảnh báo theo phiếu, liên kết sự cố với kiểm kê và đối chiếu kết quả với Sales |
| Mọi lệnh ghi | Inventory có `common/operation_requests.sql` với unique tenant/type/key, hash, trạng thái và kết quả, `common/outbox_events.sql` giữ sự kiện chờ gửi. Bootstrap Product chưa nạp hai mẫu này | BE so hash và trả kết quả, bên nhận chống lặp nếu dùng sự kiện. Product cần cách lưu kết quả và lịch sử. Xem xét bổ sung dữ liệu sau review, chưa sửa baseline |

### Kịch bản Given / When / Then

Áp dụng cả trên BE khi bỏ qua FE. Kịch bản có ĐX/XN là tiêu chí dự kiến nếu thông qua.

| FR | Given · Ban đầu | When · Thao tác | Then · Kết quả |
|---|---|---|---|
| Tất cả | Người hộ B, Admin không quyền hộ hoặc phiên bị thu hồi | Đọc ID hộ A, xuất file, gửi lệnh hoặc tra khóa cũ | Không trả dữ liệu, không ghi thay đổi |
| PROD01–02 | Hai người cùng hộ | Tạo đồng thời SKU giống nhau, sau đó tạo hai hàng để trống SKU | Một mã nhập tay thành công, hai mã sinh khác nhau. Retry từng khóa trả đúng ID |
| PROD01–02 | Hộ A đã nhập tay SP000001 rồi ngừng bán, hộ B chưa có hàng | Mỗi hộ tạo hàng không nhập SKU, A thử nhập lại “ sp000001 ” | A nhận SP000002, B nhận SP000001, mã cũ ở A bị chặn |
| PROD02, 04 | X từng dùng barcode 00A1, sau đó đổi sang 00B2 rồi bỏ | Gán một trong hai mã cho Y cùng hộ | Từ chối cả hai, tra được lịch sử đổi/bỏ. Không chọn X bằng barcode cũ trên POS |
| PROD03 | Giá 0, 12,5 đồng hoặc chọn đổi đơn vị sau tạo | Lưu sản phẩm | Từ chối cả ba. Không làm tròn đơn giá để hợp thức hóa |
| PROD03, 04 | Ba dòng lần lượt 0,001 lít × 12.499 đ, 0,125 kg × 12.500 đ và 0,001 kg × 12.501 đ | Tính tiền trước giảm giá | Lần lượt 12, 1.563 và 13 đồng. Tổng 1.588 đồng, giữ nguyên lượng kho |
| PROD04, INV08 | Giá nháp 10.000 đ, tăng lên 12.000 đ trước giữ | Xác nhận lại và giữ thành công, sau đó tăng giá và ngừng bán, retry giữ | Đơn giữ giá 12.000 đ, vẫn thanh toán và xuất được. Đơn mới bị chặn |
| PROD05, 08 | Hàng không danh mục và hàng thuộc danh mục vừa ngừng, kết quả lọc nhiều trang | Quản lý xuất Excel | Hàng cũ không tự ngừng bán, không gán mới danh mục đã ngừng. File đủ các trang theo bộ lọc, không có cột kho |
| PROD03, INV02–04, 08 | Chai scale 0, kg scale 3 | Gửi 1,25 chai hoặc 1,2345 kg rồi nhập 1,25 kg | Hai lệnh đầu bị từ chối không ghi một phần, lệnh cuối tăng đúng 1,25 kg |
| PROD04–05, 07 | Đơn cũ giá 20, hàng thuộc danh mục A | Đổi giá 25, ngừng hàng, nhập 2, mở bán lại | Đơn cũ vẫn 20, lúc ngừng không bán mới nhưng nhập được, mở lại giữ ID và giá 25 |
| PROD06 | Chủ hộ tạo hàng với 5, Product thành công, kho lỗi | Thấy trạng thái và nút thử lại ở danh sách và chi tiết, tải lại và thử bước nhập, mất phản hồi sau khi kho ghi rồi thử tiếp | Một sản phẩm, một STOCK_IN 5, hiện trạng thái đã nhập. Nếu bỏ trống ban đầu thì S=0, không phiếu |
| PROD06, 08, INV02 | Quản lý chỉ có quyền Product, kho chỉ có quyền kho | Quản lý gửi tồn dương, kho sửa giá hoặc xuất Excel thiếu quyền | Chặn các lệnh đó. Quản lý vẫn tạo được với 0, kho có thể nhập riêng |
| INV01, 06 | A=8 | Đặt 10, 8, bỏ ngưỡng rồi làm nguồn kho mất kết nối | Chỉ cảnh báo ở 10, bỏ về NULL, khi lỗi không hiển thị tồn giả |
| INV01, 06 | Hàng ngừng bán S=5, R=5, minimum=3 | Mở danh sách rồi đổi ngưỡng về 0 | Vẫn hiện “Đã giữ hết”, ban đầu dưới ngưỡng, sau không cảnh báo. Hàng ngừng có S=0 chỉ hiện khi tìm/lọc phù hợp |
| INV02–03 | Quét cùng mã chai hai lần, quét mã kg, nhập 1,25 kg rồi quét lại mã kg | Xem lại phiếu rồi thử gửi hai dòng trùng product_id trực tiếp | Hai dòng trên form gồm 2 chai và 1,25 kg. BE từ chối phiếu trùng dòng, không ghi kho |
| INV02–03 | Phiếu có X và Y, Y đang đếm | Xác nhận, sửa dòng lỗi rồi gửi lại sau khi được phép | Lần đầu báo đúng Y, không ghi X. Thành công ghi một phiếu, mỗi dòng đúng một giao dịch |
| INV03 | Đang xuất 5, A giảm từ 10 xuống 7 hoặc 4 | Xác nhận | Nếu còn 7 thì xuất ngay. Nếu còn 4 thì báo 4 và từ chối cả phiếu, không tự nhả giữ |
| INV03 | Phiếu hỏng hoặc thất thoát đã ghi, mất phản hồi | Gửi lại cùng khóa, thử chuyển lại cảnh báo khi gặp lỗi | Phát cảnh báo ngay cho Chủ hộ đúng hộ, không lặp cảnh báo hay xuất lần hai. Phiếu bị từ chối không phát cảnh báo |
| INV02–03, 07 | Nhập nhầm 100 thay vì 10, A đủ | Nhân viên thử bù, Chủ hộ bù 90 đồng thời hai lần rồi thử bù vượt phần còn lại | Chỉ một lần −90 thành công, giữ nguyên dòng gốc, truy được tham chiếu. Nếu A < 90 thì chặn bù 90 |
| INV07 | An kiểm kê dẫn tới ADJUSTMENT −5, Bình có quyền đọc sổ cùng hộ | Bình tra giao dịch và thử mở phiên của An | Thấy −5 trong sổ, bị chặn xem phiên và yêu cầu của An |
| INV02–03, 07 | S=8, R=3 | Xuất 5 nhưng ghi lịch sử lỗi, sau đó thực hiện thành công và gửi lại | Lỗi giữ 8/3, cuối cùng 3/3 với đúng một STOCK_OUT |
| INV04, 08 | X đang giữ hàng, Y khác X | Mở đếm X, sau khi nhả hợp lệ mở lại rồi người thứ hai cũng mở | Lần đầu bị chặn, sau chỉ một phiên X, không cho giữ X trong phiên, Y bán bình thường |
| INV04 | An mở X lúc 09:00, Bình mở Y | An mở thêm Z rồi đóng trang và quay lại | X và Y được đếm song song. Chặn Z, hiện “Tiếp tục kiểm kê” cho An, hạn X vẫn 09:15 |
| INV04 | Phiên 09:00, gia hạn 09:14, retry cùng khóa, gia hạn lần hai 09:24 | Thử lần ba rồi gửi lúc 09:35 | Hai hạn mới 09:25 và 09:35. Chặn lần ba. Phiên hết hạn, không nhận kết quả, mở lại giao dịch |
| INV04, 07 | Phiên của An đang mở | Bình thử hủy, Chủ hộ hủy thiếu lý do rồi bổ sung lý do | Chỉ lần cuối thành công. Lưu CANCELLED, không có kết quả hoặc giao dịch. Bình không đọc được phiên bằng ID, Chủ hộ xem được |
| INV04 | S=100, trong đó 5 hỏng, 20 mới giao để riêng | Nhập 96 rồi sửa 95, chọn “Khác” để trống mô tả, sau đó chọn “Hàng hư hỏng” và gửi | Chỉ sau nhập mới thấy S và Δ. Chặn mô tả trống. Δ=−5, không xuất hỏng lần nữa. Được nhập riêng 20 sau gửi |
| INV04–05 | Chủ hộ duy nhất đếm lệch | Chọn “Chưa xác định nguyên nhân” và lưu | Có kết quả, mở khóa, không có PENDING. Nếu đếm khớp thì không cần lý do, không sinh giao dịch |
| INV04–05, 07 | Yêu cầu chờ đúng 3 ngày rồi thêm 1 phút | Người gửi rút có lý do cùng lúc Chủ hộ duyệt | Chỉ đánh dấu khi quá 3 ngày, không tự hết hạn. Chỉ một kết quả cuối. Nếu rút thắng, S không đổi, đếm lại khớp vẫn liên kết bản cũ |
| INV05, 07 | Chủ hộ từ chối thiếu lý do rồi bổ sung | Người gửi lọc REJECTED và chọn “Kiểm kê lại” | Chỉ lần đủ lý do được ghi. Hiện người, thời điểm và lý do. Kết quả mới dẫn tới yêu cầu cũ |
| INV04, 08 | X nằm trong nháp và đang đếm | Tìm X, thêm X và xác nhận giữ, sau đó gửi kết quả lệch âm | Khi đếm thấy nhãn và hạn, không thêm hay giữ, vẫn giữ dòng nháp. Sau gửi chỉ cảnh báo trên kho và POS, A không đổi. Hết PENDING thì gỡ cảnh báo |
| INV04–05 | S=100 đếm 95, gửi | Bán 10 sau gửi rồi Chủ hộ khác người gửi duyệt và retry | S=85, một ADJUSTMENT, không khóa lúc chờ |
| INV05 | S=4, R=3, Δ=−2 | Tự duyệt, rồi Chủ hộ khác duyệt, cuối cùng từ chối có lý do | Hai lần duyệt đều bị chặn, vẫn PENDING trước khi từ chối. REJECTED không thể duyệt lại, S=4 |
| INV08 | Một chai cuối | Hai đơn giữ cùng lúc | Chỉ một thành công, S=R=1. Đơn khác gồm hàng đủ và chai này bị từ chối toàn bộ |
| INV08–09 | Giữ 3 lúc 09:00, retry 09:08 | 09:10 Payment chưa rõ, sau đó xác nhận đã thu, xuất mất phản hồi | Hạn vẫn 09:10, giữ R đến khi xử lý, xuất đúng một lần, Sales tra lại rồi mới hoàn tất |
| INV08–09 | Đã nhả sau khi đóng thu an toàn | Nhận báo đã thu muộn sau khi hàng được giữ cho đơn khác | Báo ngay Chủ hộ và chuyển đối chiếu, không chờ lịch kiểm tra, không giữ lại hoặc xuất hàng của đơn khác |
| INV08 | Đơn có một dòng thiếu, một dòng đang đếm và một dòng đủ | Chuyển sang thanh toán | Trả cả hai lỗi và lượng tương ứng, không giữ dòng nào |
| INV08 | Đã giữ, chọn sửa | Hủy ở cảnh báo, sau đó đồng ý nhưng chưa xác nhận nhả | Lần đầu giữ nguyên, lần sau chặn sửa đến khi nhả thành công. Khi giữ lại phải kiểm tra giá và tồn mới |
| INV08 | Giữ 09:00, đóng trang rồi mở lại 09:08 | QR chưa rõ, sau đó xác minh thất bại và không còn khả năng thu | Cảnh báo còn 2 phút. Chỉ lúc đã xác minh thất bại mới cho thử lại, hạn vẫn 09:10 |
| INV08 | Đơn đã giữ chưa trả tiền | Hủy thiếu lý do, sau đó chọn lý do và đóng thu an toàn | Chặn lần đầu, lần sau lưu lý do, chỉ nhả một lần. Nếu hết hạn an toàn thì kết thúc đơn cũ, sao chép sang nháp mới phải giữ lại |
| INV08 | Đã quá hạn, Payment chưa rõ | Chuyển xử lý thủ công và xem chi tiết R | Vẫn giữ, theo dõi tới khi xác minh. Nhân viên kho thấy tổng khớp R nhưng không thấy dữ liệu khách, tiền hoặc nút nhả |
| INV09 | Đã thu, có một dòng lệch | Order yêu cầu xuất | Không dòng nào bị trừ, chưa COMPLETED, không cấp biên nhận bán, chuyển đối chiếu |
| INV09 | Kho đã ghi xuất nhưng mất phản hồi | Order tự thử lại và thu ngân kiểm tra cùng lúc | Cùng mã thao tác, trả cùng tham chiếu, mỗi dòng một SALE_OUT, chỉ hoàn tất sau xác nhận, không thu lại |
| INV10 | Bán và cho trả 5, đã nhận 2 gồm 1 hỏng | Retry rồi gửi hai phiếu mỗi phiếu 2 cùng lúc | Lần đầu tăng 1, retry không tăng, chỉ một phiếu mới được nhận. Tổng nhận 4, không vượt 5 |
| INV10 | Bán 5, Sales cho trả 2 | Hoàn tiền trước, nhận 2 toàn hỏng, xin nhận thêm 1 cùng dòng trả | S không đổi, lịch sử ghi 2 hỏng, chặn lần thêm dù còn dưới 5 |
| INV10 · T01–T04, T12 | Khách mang hàng chưa được duyệt và hàng chưa rõ tình trạng | Thu ngân thử xác nhận, sau đó kho nhận phần đã duyệt và phân loại rõ khi chưa hoàn tiền | Chặn thu ngân thiếu quyền. Hàng chờ để riêng, ghi nhãn, chưa ghi phiếu hoặc tăng tồn. Phần đủ điều kiện được nhận |
| INV10 · T05–T08 | Phiếu chọn X và Y cùng yêu cầu, Y đang đếm | Xác nhận rồi bỏ Y và xác nhận lại | Lần đầu không ghi X hoặc Y, giữ nội dung form, không lưu nháp. Lần sau chỉ ghi X. Chặn lặp dòng hoặc trộn hai mã trả |
| INV10 · T09–T11 | X nhận 3 hỏng 1, Y nhận 2 hỏng 2 | Chọn “Khác” thiếu mô tả, sau đó bổ sung và gửi lại khi mất phản hồi | Lần lỗi không ghi phiếu hay cảnh báo. Sau thành công chỉ X tăng 2, Y không đổi, Chủ hộ nhận đúng một cảnh báo gộp cả hai dòng |
| INV10 · T13, T15 | Dòng được duyệt 5, đã nhận 2 gồm 1 hỏng, lượng xuất gốc còn đủ | Nhập 4 rồi sửa về 3, Sales nhận lại cùng kết quả hai lần | Báo còn 3, không tự sửa. Sau xác nhận, dòng đã nhận đủ 5. Nếu dòng khác còn thiếu thì vẫn PARTIAL, đủ mọi dòng mới RECEIVED |
| INV10 · T14 | Thực nhận 3 nhưng đã xác nhận 5 | Phát hiện sai và xử lý chênh lệch qua kiểm kê | Báo cả Chủ hộ và Sales, liên kết phiếu gốc. Điều chỉnh được duyệt chỉ sửa S, không tự phục hồi hạn mức hoặc sửa tiền hoàn |
| INV10 · T14 | Nhận đủ 5 nhưng ghi nhầm một hàng hỏng thành hàng tốt | Báo sai phân loại sau khi xác nhận | Vẫn báo cả hai bên, không sửa phiếu gốc hoặc bù trực tiếp RETURN_IN |

Các chỉ tiêu 500 người dùng đồng thời, độ trễ và coverage trong SRS cần nhóm xác định phạm vi module, tải đọc/ghi, dữ liệu, môi trường, cách đo và bộ test trước khi nghiệm thu. Chưa có kết quả đo trong tài liệu này.

## 10. Giai đoạn và điểm cần chốt

| Giai đoạn | Phạm vi và phụ thuộc | Điều kiện hoàn tất |
|---|---|---|
| 1 · Product và kho cơ bản | PROD01–08, INV01–03, 06–07 phần cơ bản. Cần quyền Auth, đường truy cập Product, dữ liệu chống lặp và nguồn số dư thật | Tạo đến nhập đầu phục hồi được, phiếu nhiều dòng, bù, quét mã, ngưỡng, cảnh báo K08 và Excel đúng quyền, số dư khớp sổ và cách ly hộ |
| 2 · Kiểm kê | INV04–05 và lịch sử. Cần dữ liệu phiên, trạng thái rút và kiểm soát quyền theo §6 | Thử đồng thời, mất mạng, hết phiên, gia hạn, rút, phạm vi lịch sử, chặn tự duyệt, từ chối và cộng Δ sau giao dịch đều đạt tiêu chí |
| 3 · Tích hợp bán | INV08–09, lịch sử giữ, kiểm tra lại phiên đếm và POS. Cần Order, Payment và xác thực service | Kiểm chứng liên service giữ toàn đơn, thu và xuất một lần, receipt sau xác nhận, nhả an toàn và đối soát khi lỗi |
| 4 · Nhận trả và hoàn thiện | INV10, hoàn tất INV07, đối chiếu toàn bộ FR. Cần hạn mức trả Sales và dòng xuất gốc | Kiểm chứng trả từng phần, hỏng, ghi nhãn hàng chờ, cảnh báo theo phiếu, báo sai cho hai bên, vượt tổng, retry và hồi quy các giai đoạn trước. Đánh giá mục tiêu phi chức năng đã thống nhất |

**Các quyết định cần review trước thiết kế**

- **Product/Kho** đã chốt P01–P16 ở §5 cùng K01–K18, T01–T15 và 25 quyết định kiểm kê ở §6. Đã chốt bổ sung: (`XN-AUTH-06`) `ZERO_BALANCE_INIT` yêu cầu `product.manage` và `POSITIVE_INITIAL_STOCK` yêu cầu `inventory.stock_in`; (`XN-DESIGN-01`) cảnh báo K08 lưu bền vững trong `inventory_alerts` và FE polling 15 giây khi Chủ hộ online (không tự đánh dấu đã đọc khi tải danh sách, không reload bảng tồn kho); (`XN-DESIGN-02`) mỗi dòng giao dịch gốc `STOCK_IN`/`STOCK_OUT` thủ công được bù thành công tối đa một lần (`0 < qty <= |original_delta|`, bảo vệ bằng unique constraint DB). R01–R18 ở §7 đã chốt phía Product/Kho. Các điểm dưới đây cần phối hợp liên nhóm.
- **Auth** chốt mã quyền Product, xuất file, quyền nhập đầu độc lập, quyền bù chỉ dành cho Chủ hộ quyền xem và yêu cầu đối chiếu theo R16 và cách xác minh service gắn tenant.
- **Order/POS** thống nhất cách bảo đảm giá và trạng thái lúc giữ thành công theo P15, làm tròn HALF_UP từng dòng theo §5, dữ liệu dòng, giữ toàn đơn, khóa lặp, hạn trả về, xác nhận xuất trước COMPLETED và hạn mức trả theo dòng. Phối hợp luồng sửa sau cảnh báo, tạo lại đơn hết hạn, thử xuất cùng mã và cảnh báo thu muộn ngay cho Chủ hộ. Thống nhất cách POS lấy hạn phiên và cảnh báo điều chỉnh giảm theo §6–7. Thống nhất cập nhật tiến độ theo từng phiếu và đối chiếu khi xác nhận sai theo T14–T15.
- **Payment và Order** xác nhận cách phân biệt thất bại cuối của một lần thử với đóng thu toàn đơn, bằng chứng đã thu, tần suất và mốc chuyển xử lý R15, trách nhiệm đối soát và kênh cảnh báo ngay cho Chủ hộ theo R17.
- **DB** rà soát nhóm phiếu, liên kết bù, truy vết cảnh báo và sai sót tiếp nhận trả, lưu phiên đếm, dãy SKU theo hộ, bảo lưu barcode cũ, lịch sử Product/ngưỡng, liên kết tồn đầu, chống lặp Product và khả năng truy vết đối soát. Chỉ xem xét migration sau khi thống nhất thiết kế.
