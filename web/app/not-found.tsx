import Link from "next/link";
export default function NotFound() {
  return (
    <main className="auth-screen">
      <div className="auth-card auth-intro">
        <h1>Không tìm thấy trang</h1>
        <p>Đường dẫn này không tồn tại trong RagPOS.</p>
        <Link href="/overview" className="button button-primary">
          Về tổng quan
        </Link>
        <Link href="/login" className="text-link">
          Đăng nhập
        </Link>
      </div>
    </main>
  );
}
