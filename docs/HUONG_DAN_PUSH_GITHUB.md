# Push bản tích hợp cơ sở dữ liệu vào GitHub đang có

Bạn đã clone repository RagPOS về máy. Dùng lại thư mục clone và remote `origin` hiện có; không tạo repository mới, không chạy lại `git init`, không thêm `origin` hoặc đổi tên nhánh chính chỉ để cập nhật database.

## 1. Kiểm tra đúng thư mục và lưu thay đổi hiện có

Mở thư mục clone bằng VS Code → Terminal → New Terminal:

```bash
git status
git remote -v
git branch --show-current
```

Nếu URL `origin` đúng repository của bạn, giữ nguyên. Nếu báo `not a git repository`, terminal đang ở sai thư mục; quay lại bản clone có `.git`.

Nếu còn thay đổi chưa commit, lưu chúng thành commit hoặc sao lưu ra ngoài thư mục trước. Không dùng `reset --hard`, xóa `.git` hay force push để bỏ qua thay đổi chưa hiểu rõ.

Khi working tree sạch:

```bash
git pull --ff-only
git switch -c db/word-schema-integration
```

Nếu `pull` báo lỗi, xử lý lỗi trước khi tiếp tục. Nếu tên nhánh trên đã tồn tại, chọn tên mới như `db/word-schema-integration-v2` và dùng cùng tên trong lệnh push bên dưới.

## 2. Chép bản tích hợp vào bản clone

Giải nén ZIP sản phẩm ở nơi khác. Mở thư mục `RagPOS` bên trong, chép toàn bộ **nội dung** vào thư mục clone và chọn thay thế file trùng.

- Giữ `.git` của bản clone để bảo toàn lịch sử và kết nối GitHub.
- Giữ `.env` và `.env.local-db` riêng nếu đã có; ZIP không chứa các file mật khẩu này.
- Không tạo `RagPOS/RagPOS`. Các file `compose.yaml`, `compose.local.yaml` phải nằm ở root clone cùng `web`, `services`.
- Không chép root của bộ `RagPOS_Database_Starter` độc lập trước đây vào RagPOS; bản tích hợp đúng đặt SQL tại `infra/postgres`.

Nếu trước đây đã chép nhiều file Starter vào repository và chưa rõ file nào thuộc dự án, sao lưu riêng rồi dùng một bản clone sạch để áp dụng gói tích hợp. Không tự xóa file đang có dữ liệu hoặc thay đổi chưa lưu.

## 3. Kiểm tra chạy trên máy

Mở Docker Desktop rồi chạy ở root dự án:

```powershell
.\scripts\start-local.ps1
```

Lệnh này tạo cấu hình riêng khi cần, build, chạy local và kiểm tra SQL. Đọc [hướng dẫn tích hợp](HUONG_DAN_TICH_HOP_CSDL.md) nếu cần chạy thủ công, đổi cổng hoặc kiểm tra lỗi. Chỉ tiếp tục commit khi đã xem kết quả phù hợp với môi trường của bạn.

## 4. Chọn file để commit

```bash
git status
git diff --stat
git diff
```

Xem các thay đổi cấu hình backend, Compose, `infra/postgres`, script và tài liệu. Sau đó:

```bash
git add .
git diff --cached --name-only
```

Danh sách phải không có `.env`, `.env.local-db`, bản dump/backup, `target`, `.next` hoặc `node_modules`. `.gitignore` loại các file này nếu trước đó chưa được Git theo dõi. Nếu `.env` hoặc `.env.local-db` đã bị theo dõi, bỏ khỏi commit tương lai nhưng giữ file trên máy:

```bash
git rm --cached --ignore-unmatch .env .env.local-db
```

Nếu mật khẩu thật từng được push lên GitHub, đổi mật khẩu đó; thêm `.gitignore` hoặc bỏ theo dõi file không xóa bí mật khỏi lịch sử cũ.

## 5. Commit và push vào remote cũ

```bash
git commit -m "Integrate Word database schema with RagPOS services"
git push -u origin db/word-schema-integration
```

Nếu bạn đặt tên nhánh khác ở bước 1, thay tên trong lệnh push cho khớp. Git có thể mở cửa sổ đăng nhập GitHub; hoàn tất đăng nhập trên máy bạn, không thêm mật khẩu hoặc token vào URL.

Nếu commit yêu cầu danh tính tác giả lần đầu, đặt trong repository này:

```bash
git config user.name "TEN_CUA_BAN"
git config user.email "EMAIL_GITHUB_CUA_BAN"
```

Có thể dùng email noreply trong GitHub Settings → Emails. Sau đó chạy lại commit và push.

## 6. Đưa thay đổi vào nhánh chính

Mở repository GitHub cũ và chọn **Compare & pull request** cho nhánh `db/word-schema-integration`. Kiểm tra nhánh đích mà nhóm đang dùng, thường là `main` hoặc `master`, rồi chọn **Create pull request**.

Xem diff, kết quả kiểm tra và ý kiến nhóm trước khi merge. Push chỉ đưa code lên nhánh mới; merge Pull Request mới đưa thay đổi vào nhánh chính. Không cần đổi tên `main`/`master` của dự án.

Nếu GitHub từ chối push do nhánh từ xa có commit khác, không dùng `--force`. Đọc thông báo, lưu thay đổi cục bộ và cập nhật lịch sử phù hợp; với nhánh mới riêng của bạn thường không có xung đột này.

## 7. Cách làm bằng giao diện VS Code

Sau khi tạo nhánh, chép code và kiểm tra chạy, mở **Source Control** ở thanh bên trái. Xem từng file thay đổi, chọn **Stage Changes**, nhập nội dung commit và chọn **Commit**. Chọn **Publish Branch/Push** để đẩy nhánh hiện tại lên remote `origin`, sau đó tạo Pull Request trên GitHub.

GitHub lưu SQL, cấu hình và lịch sử code. `git push` không chuyển dữ liệu đang có trong Docker volume hoặc Neon/Neo4j; muốn giữ dữ liệu đó cần sao lưu riêng.
