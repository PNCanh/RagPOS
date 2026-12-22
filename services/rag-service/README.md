# rag-service: trợ lý RagPOS

Một trợ lý hỏi đáp duy nhất (`/api/law/conversations`). Trợ lý chỉ trả lời từ dữ liệu trong cơ sở dữ liệu của ứng dụng và các tệp chủ hộ tải lên. Không có kho văn bản dựng sẵn.

| Nguồn | Lấy từ đâu | Ai dùng được |
|---|---|---|
| Dữ liệu bán hàng: doanh thu, sản phẩm bán chạy, đơn hàng, tồn kho và lịch sử nhập xuất | report-, order-, inventory-service, gọi bằng chính phiên đăng nhập của người hỏi | Theo quyền sẵn có (`report.view`, `sales.order.read.*`, `inventory.read`, `inventory.history.read`) |
| Dữ liệu cửa hàng: danh mục sản phẩm (giá, danh mục, mã vạch, tồn kho), tài khoản nhân sự và quyền của từng người | product-, inventory-, authentication-service, cũng bằng phiên của người hỏi | `product.read`, `inventory.read`, `staff.read` (chủ hộ có đủ) |
| Văn bản pháp luật (loại `LAW`) chủ hộ tải lên | `knowledge_db.store_documents`, `store_chunks` | Mọi người trong hộ có `law.access` |
| Tài liệu cửa hàng (loại `STORE`): sự kiện, khuyến mãi, nội quy, nhà cung cấp... | `knowledge_db.store_documents`, `store_chunks` | `knowledge.manage` (OWNER) |

## Luồng trả lời

1. **Diễn đạt lại** (mô hình ngôn ngữ, nếu có): câu hỏi và lịch sử gần nhất thành một câu hỏi độc lập. Ví dụ, sau câu hỏi về doanh thu, "còn hôm qua?" thành "Doanh thu hôm qua là bao nhiêu?". Mô hình lỗi thì dùng nguyên câu hỏi.
2. **Định tuyến** (code, `QuestionRouter`, không dùng mô hình):
   - Ý định nhận theo từ khóa không dấu: doanh thu, bán chạy, đơn hàng, tồn/nhập/xuất kho.
   - Ngày đọc được theo các dạng dd/mm/yyyy, mm/dd/yyyy khi số thứ hai lớn hơn 12, yyyy-mm-dd, "ngày 5 tháng 3", "tháng 11/2026", hôm nay/hôm qua, tuần/tháng/năm này/trước, "7 ngày qua", "từ ... đến ...". Tối đa hai khoảng để so sánh. Giờ tính theo Asia/Ho_Chi_Minh.
   - Tên sản phẩm lấy trong ngoặc kép, hoặc từ sau "sản phẩm" / "mặt hàng" / "giá của".
   - Nhân sự: "có bao nhiêu nhân viên", "danh sách quản lý", "quyền của Lê Lan". Số lượng theo vai trò, trạng thái và quyền hiệu lực (kèm quyền được cấp thêm hay bị thu hồi) do code tính.
   - Sản phẩm: lọc theo giá ("dưới 20k", "từ 10.000 đến 30.000 đồng", "trên 1,5 triệu"), tồn kho ("dưới 10", "sắp hết", "hết hàng"), danh mục, sắp xếp rẻ nhất/đắt nhất. Việc lọc và đếm làm trong code. Câu hỏi về nhập/xuất kho đọc lịch sử kho.
   - Câu hỏi không có ý định bán hàng thì tìm trong tài liệu. Câu có từ ngữ pháp luật (thuế, nghị định, xử phạt...) mà không nêu ngày thì tìm văn bản `LAW` trước, `STORE` sau.
   - Câu tiếp nối chỉ nêu thời gian thì giữ chủ đề của câu hỏi trước.
3. **Thu thập**: các nguồn được đánh số.
   - Số liệu lấy từ service, không do mô hình tự sinh.
   - Đoạn tài liệu tìm theo kiểu lai: toàn văn bỏ dấu cộng vector, gộp bằng RRF.
   - Lỗi quyền hoặc service ngừng cũng thành một nguồn, để câu trả lời nói rõ lý do.
4. **Trả lời** (mô hình ngôn ngữ, nếu có): mô hình chỉ được dùng các nguồn đó, trả lời thẳng vào câu hỏi ngay câu đầu, không chèn ký hiệu [n], và trả về JSON `{status, answer, citations}` với chỉ những nguồn thực sự dùng. Câu trả lời của mô hình bị bỏ, thay bằng câu trả lời ghép từ chính các nguồn kèm trích dẫn, khi:
   - không trích dẫn nguồn hợp lệ nào;
   - có con số không xuất hiện trong nguồn hoặc trong câu hỏi;
   - mô hình lỗi.

   Câu trả lời ghép là chính dữ liệu được hỏi (hoặc đoạn tài liệu phù hợp nhất). Giao diện chỉ hiện một dòng "Nguồn: …".
5. Câu hỏi, câu trả lời và trích dẫn được lưu vào hội thoại của người dùng. Trích dẫn có `kind` là `DOCUMENT` (kèm `category` `LAW`/`STORE`) hoặc `DATA`.

Không có `LLM_API_KEY` thì bỏ bước 1 và 4. Trợ lý vẫn đọc được số liệu và tài liệu, chỉ trả lời bằng chính các nguồn.

## Tài liệu

- `GET /api/knowledge/documents`: danh sách tài liệu.
- `POST /api/knowledge/documents?fileName=<tên tệp>&category=LAW|STORE`: thân request là nội dung tệp (`application/octet-stream`), tối đa 10 MB, định dạng PDF, DOCX, XLSX, TXT/MD/CSV.
  - Nội dung được bóc tách bằng PDFBox/Apache POI, chia thành đoạn khoảng 500 ký tự và tạo embedding cục bộ.
  - Tệp trùng nội dung bị từ chối (409).
  - PDF dạng ảnh scan không có chữ bị từ chối (400).
- `DELETE /api/knowledge/documents/{id}`: xóa tài liệu. Các câu trả lời cũ trích dẫn tài liệu này hiện "không còn hiện hành".

## Embedding cục bộ

Embedding chạy ngay trong Java bằng ONNX Runtime và tokenizer của DJL, không gửi văn bản ra ngoài.

- Mô hình: [Xenova/paraphrase-multilingual-MiniLM-L12-v2](https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2), bản `onnx/model_quantized.onnx` (int8, 384 chiều, có tiếng Việt).
- Ảnh Docker (`services/rag-service/Dockerfile`) tự tải mô hình ở một revision cố định và kiểm tra SHA-256.
- Khi chạy ngoài Docker, tải `onnx/model_quantized.onnx` và `tokenizer.json` vào `services/rag-service/models/paraphrase-multilingual-MiniLM-L12-v2/` (thư mục bị gitignore), hoặc đặt `RAG_EMBEDDING_MODEL_DIR`.
- Thiếu mô hình thì service vẫn chạy và chỉ tìm toàn văn.

## Cấu hình

Đặt trong `.env` ở thư mục gốc repo:

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `LLM_API_KEY` | (trống) | Khóa API chat tương thích OpenAI. Câu hỏi, số liệu và đoạn tài liệu liên quan được gửi tới nhà cung cấp này. |
| `LLM_BASE_URL` | `https://api.openai.com` | Địa chỉ API. |
| `LLM_CHAT_PATH` | `/v1/chat/completions` | Đường dẫn endpoint chat dưới `LLM_BASE_URL`. |
| `LLM_CHAT_MODEL` | `gpt-4o-mini` | Mô hình chat. Có thể ghi nhiều mô hình, cách nhau bằng dấu phẩy: mô hình sau được dùng khi mô hình trước lỗi hoặc câu trả lời của nó bị loại (số liệu không có trong nguồn, không phải tiếng Việt, báo "không có dữ liệu" khi đã có dữ liệu). |
| `LLM_GATEWAY_ID` | (trống) | Mã AI Gateway của Cloudflare, gửi trong header `cf-aig-gateway-id`. |
| `RAG_EMBEDDING_MODEL_DIR` | `models/paraphrase-multilingual-MiniLM-L12-v2` | Thư mục chứa `model_quantized.onnx` và `tokenizer.json`. |

### Dùng Cloudflare Workers AI

Các mô hình Workers AI dùng hạn mức Neuron miễn phí hằng ngày. Đi qua AI Gateway thì có thêm cache, log và giới hạn tần suất.

```
LLM_API_KEY=<API token Cloudflare: quyền Workers AI, hoặc token tạo riêng cho gateway>
LLM_BASE_URL=https://api.cloudflare.com/client/v4/accounts/<ACCOUNT_ID>/ai
LLM_CHAT_PATH=/v1/chat/completions
LLM_CHAT_MODEL=@cf/zai-org/glm-4.7-flash,@cf/meta/llama-3.3-70b-instruct-fp8-fast,@cf/google/gemma-4-26b-a4b-it
LLM_GATEWAY_ID=<mã gateway>
```

Với Workers AI, request tắt chế độ suy luận (`chat_template_kwargs.enable_thinking=false`) của các mô hình như GLM, Gemma: bật thì mất 20–40 giây và có thể hết `max_tokens` trước khi viết câu trả lời. Thứ tự trên xếp theo kết quả thử với dữ liệu demo: GLM 4.7 Flash nhanh nhất (1–2 giây) và viết tiếng Việt chuẩn; Llama 3.3 bản fp8 hay viết sai dấu ở câu trả lời dài; Gemma 4 đôi khi trả JSON bị cắt. Mô hình bị Cloudflare ngừng hỗ trợ trả HTTP 410 (ví dụ `@cf/nvidia/nemotron-3-120b-a12b` từ 20/11/2026) và bị bỏ qua sang mô hình kế tiếp.

Token tạo riêng cho một gateway bắt buộc phải có `LLM_GATEWAY_ID`. Embedding vẫn chạy cục bộ, không tốn Neuron.

## Kiểm thử

```cmd
mvnw test
```

Test dùng PostgreSQL pgvector qua Testcontainers (cần Docker). Mô hình chat, embedding và các service bán hàng được thay bằng stub. `LocalEmbeddingClientTest` chạy mô hình thật nếu đã tải về, nếu chưa thì bỏ qua.
