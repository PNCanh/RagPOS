# Chạy chatbot RAG

1. Mở CMD tại `services\rag-service`.
2. Cài Python 3.11 hoặc 3.12 và tạo môi trường (chỉ cần làm lần đầu):

   ```cmd
   py -3.12 -m venv .venv
   .venv\Scripts\python.exe -m pip install torch --index-url https://download.pytorch.org/whl/cpu
   .venv\Scripts\python.exe -m pip install -r requirements.txt
   ```

3. Đặt `GEMINI_API_KEY` trong file `.env` ở thư mục gốc repo (file env chung của dự án). Có thể đặt `GEMINI_MODEL`; mặc định là `gemini-3.5-flash-lite`. Câu hỏi và các đoạn tài liệu được gửi tới Gemini.
4. Chạy một lệnh để bắt đầu hội thoại liên tục:

   ```cmd
   run_chat.bat
   ```

   Nhập `/exit` để thoát. Nếu chưa có index, lần chạy đầu sẽ tự tạo index từ `src\main\resources\knowledgebase`. Sau khi thêm hoặc sửa tài liệu, cập nhật index bằng:

   ```cmd
   set "PYTHONPATH=%CD%\src"
   .venv\Scripts\python.exe -m main index
   ```

Các thiết lập model, số lần thử lại Gemini khi gặp lỗi tạm thời, ngưỡng truy xuất, trọng số, giới hạn chunk và regex nhận diện tiêu đề đều nằm trong `src\main\settings.py` dưới dạng `RagSettings`.
