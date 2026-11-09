"use client";
import Link from "next/link";
export default function ErrorPage({
  reset,
}: {
  error: Error & { digest?: string };
  reset: () => void;
}) {
  return (
    <main className="auth-screen">
      <div className="auth-card auth-intro">
        <h1>Chưa thể hiển thị trang</h1>
        <p>Vui lòng thử lại hoặc quay về trang đăng nhập.</p>
        <button className="button button-primary" onClick={reset}>
          Thử lại
        </button>
        <Link href="/login" className="text-link">
          Về đăng nhập
        </Link>
      </div>
    </main>
  );
}
