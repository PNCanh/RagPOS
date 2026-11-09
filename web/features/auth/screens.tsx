"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useId, useState, type FormEvent, type ReactNode } from "react";
import { Brand, Button, Field, Icon } from "@/components/ui";
import { useDemo } from "@/features/demo/provider";
import { DEMO_TODAY, ROLE_LABELS } from "@/features/demo/data";
import type { Role } from "@/types/ragpos";

function AuthFrame({
  title,
  description,
  children,
  wide = false,
}: {
  title: string;
  description: string;
  children: ReactNode;
  wide?: boolean;
}) {
  return (
    <main className="auth-screen">
      <section className={`auth-card ${wide ? "auth-wide" : ""}`}>
        <div className="auth-brand">
          <Brand />
        </div>
        <div className="auth-intro">
          <h1>{title}</h1>
          <p>{description}</p>
        </div>
        {children}
      </section>
      <footer className="auth-footer">
        <span>© 2026 RagPOS</span>
        <span>|</span>
        <Link href="/forgot-password">Cần hỗ trợ?</Link>
      </footer>
    </main>
  );
}
function PasswordField({
  label = "Mật khẩu",
  name = "password",
  autoComplete = "current-password",
  minLength,
}: {
  label?: string;
  name?: string;
  autoComplete?: string;
  minLength?: number;
}) {
  const [visible, setVisible] = useState(false);
  const id = useId();
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <div className="password-wrap">
        <input
          id={id}
          name={name}
          type={visible ? "text" : "password"}
          placeholder={`Nhập ${label.toLowerCase()}`}
          required
          minLength={minLength}
          autoComplete={autoComplete}
        />
        <button
          type="button"
          className="icon-button"
          aria-label={
            visible
              ? `Ẩn ${label.toLowerCase()}`
              : `Hiện ${label.toLowerCase()}`
          }
          aria-pressed={visible}
          onClick={() => setVisible(!visible)}
        >
          <Icon name="eye" />
        </button>
      </div>
    </div>
  );
}
export function LoginScreen() {
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const login = String(data.get("login") ?? "").trim();
    if (!/^\S+@\S+\.\S+$/.test(login) && !/^\+?[\d\s]{9,15}$/.test(login)) {
      setError("Vui lòng nhập email hoặc số điện thoại hợp lệ.");
      return;
    }
    setError(
      "Biểu mẫu đã hợp lệ. Xác thực tài khoản sẽ hoạt động khi kết nối backend; bạn có thể chọn Xem thử giao diện bên dưới.",
    );
  }
  return (
    <AuthFrame
      title="Đăng nhập vào RagPOS"
      description="Quản lý kinh doanh trong một không gian."
    >
      <form className="auth-form" onSubmit={submit}>
        <Field
          label="Mã Hộ Kinh Doanh (nếu có)"
          name="tenant"
          placeholder="Nhập mã hộ kinh doanh"
          autoComplete="organization"
        />
        <Field
          label="Email hoặc số điện thoại"
          name="login"
          placeholder="Nhập địa chỉ email hoặc số điện thoại"
          autoComplete="username"
          required
        />
        <PasswordField />
        <div className="auth-helper">
          <Link className="text-link" href="/forgot-password">
            Quên mật khẩu?
          </Link>
        </div>
        {error && (
          <p role="alert" className="form-note">
            {error}
          </p>
        )}
        <Button className="button-full">Đăng nhập</Button>
      </form>
      <div className="row security-note">
        <Icon name="lock" size={16} />
        Thông tin của bạn được bảo mật an toàn
      </div>
      <div className="auth-bottom stack">
        <Link className="text-link" href="/register">
          Chưa có tài khoản? Đăng ký mở gian hàng
        </Link>
        <Link className="text-link muted" href="/demo">
          Xem thử giao diện với dữ liệu mẫu →
        </Link>
      </div>
    </AuthFrame>
  );
}
export function RegisterScreen() {
  const { setTenants } = useDemo();
  const [done, setDone] = useState(false);
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const phone = String(data.get("phone"));
    const tax = String(data.get("tax"));
    if (!/^\+?[\d\s]{9,15}$/.test(phone)) {
      setError("Số điện thoại chưa hợp lệ.");
      return;
    }
    if (!/^\d{10}(?:-?\d{3})?$/.test(tax)) {
      setError("Mã số thuế cần có 10 hoặc 13 chữ số.");
      return;
    }
    setTenants((items) => [
      ...items,
      {
        id: `HKD-${items.length + 1}`,
        name: String(data.get("storeName")).trim(),
        owner: String(data.get("owner")).trim(),
        joined: DEMO_TODAY,
        status: "pending",
      },
    ]);
    setDone(true);
    setError("");
  }
  return (
    <AuthFrame
      title="RagPOS - Mở gian hàng"
      description="Đăng ký tài khoản để quản lý hộ kinh doanh."
      wide
    >
      {done ? (
        <div className="stack">
          <p role="status" className="form-success">
            Đã tạo yêu cầu đăng ký mẫu ở trạng thái chờ Admin phê duyệt. Tài
            khoản thật sẽ được tạo khi tích hợp backend.
          </p>
          <Link className="button button-primary" href="/login">
            Quay lại đăng nhập
          </Link>
        </div>
      ) : (
        <form className="auth-form" onSubmit={submit}>
          <Field
            label="Tên gian hàng / Thương hiệu"
            name="storeName"
            placeholder="Nhập tên gian hàng / thương hiệu"
            required
          />
          <Field
            label="Họ và tên Chủ hộ"
            name="owner"
            placeholder="Nhập họ và tên Chủ hộ"
            autoComplete="name"
            required
          />
          <div className="form-grid">
            <Field
              label="Số điện thoại"
              name="phone"
              type="tel"
              placeholder="Nhập số điện thoại"
              autoComplete="tel"
              required
            />
            <Field
              label="Email"
              name="email"
              type="email"
              placeholder="Nhập email"
              autoComplete="email"
              required
            />
          </div>
          <PasswordField autoComplete="new-password" minLength={8} />
          <Field
            label="Mã số thuế"
            name="tax"
            placeholder="Nhập mã số thuế hộ kinh doanh"
            inputMode="numeric"
            required
          />
          <Field
            label="Địa chỉ hộ kinh doanh"
            name="address"
            placeholder="Nhập địa chỉ đầy đủ"
            autoComplete="street-address"
            required
          />
          {error && (
            <p role="alert" className="form-error">
              {error}
            </p>
          )}
          <Button className="button-full">Đăng ký hệ thống</Button>
          <p className="subtle">
            Đây là biểu mẫu xem thử. Dữ liệu chưa được gửi tới máy chủ.
          </p>
        </form>
      )}
      <Link className="text-link auth-bottom" href="/login">
        Đã có tài khoản? Đăng nhập tại đây
      </Link>
    </AuthFrame>
  );
}
export function ForgotPasswordScreen() {
  const router = useRouter();
  return (
    <AuthFrame
      title="Quên mật khẩu"
      description="Nhập email hoặc số điện thoại đã đăng ký để khôi phục tài khoản."
    >
      <form
        className="auth-form"
        onSubmit={(event) => {
          event.preventDefault();
          router.push("/reset-password");
        }}
      >
        <Field
          label="Email hoặc số điện thoại"
          name="login"
          placeholder="Nhập email hoặc số điện thoại"
          required
        />
        <Button className="button-full">Gửi yêu cầu</Button>
        <p className="form-note">
          Bản giao diện chỉ mô phỏng chuyển bước, chưa gửi OTP qua email hoặc
          SMS. Nhân viên cần liên hệ Chủ hộ hoặc Quản lý để được hỗ trợ.
        </p>
      </form>
      <Link href="/login" className="text-link auth-bottom">
        ← Quay lại đăng nhập
      </Link>
    </AuthFrame>
  );
}
export function ResetPasswordScreen() {
  const [error, setError] = useState("");
  const [done, setDone] = useState(false);
  const { notify } = useDemo();
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    if (!/^\d{6}$/.test(String(data.get("otp")))) {
      setError("Mã OTP trong bản mẫu gồm 6 chữ số.");
      return;
    }
    if (data.get("password") !== data.get("confirmation")) {
      setError("Mật khẩu xác nhận không khớp.");
      return;
    }
    setDone(true);
    setError("");
  }
  return (
    <AuthFrame
      title="Xác thực và đặt lại mật khẩu"
      description="Nhập OTP nhận được và tạo mật khẩu mới cho tài khoản."
    >
      {done ? (
        <div className="stack">
          <p className="form-success" role="status">
            Biểu mẫu đã hợp lệ. Chưa có mật khẩu nào được thay đổi vì chưa kết
            nối Auth Service.
          </p>
          <Link href="/login" className="button button-primary">
            Quay lại đăng nhập
          </Link>
        </div>
      ) : (
        <form className="auth-form" onSubmit={submit}>
          <Field
            label="Mã OTP"
            name="otp"
            placeholder="Nhập mã xác thực"
            inputMode="numeric"
            maxLength={6}
            autoComplete="one-time-code"
            required
          />
          <button
            type="button"
            className="text-link auth-helper"
            onClick={() =>
              notify(
                "Bản mẫu chưa gửi OTP. Chức năng gửi lại sẽ kết nối Auth Service.",
              )
            }
          >
            Chưa nhận được mã? Gửi lại mã
          </button>
          <PasswordField
            label="Mật khẩu mới"
            autoComplete="new-password"
            minLength={8}
          />
          <PasswordField
            label="Xác nhận mật khẩu mới"
            name="confirmation"
            autoComplete="new-password"
            minLength={8}
          />
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <p className="subtle">
            Bản mẫu kiểm tra mật khẩu tối thiểu 8 ký tự; chính sách chính thức
            do Auth Service cung cấp.
          </p>
          <Button className="button-full">Xác nhận đặt lại mật khẩu</Button>
        </form>
      )}
    </AuthFrame>
  );
}
export function PinScreen({ setup = false }: { setup?: boolean }) {
  const { staff, setRole } = useDemo();
  const [selected, setSelected] = useState(staff[0].id);
  const [pin, setPin] = useState("");
  const [confirmation, setConfirmation] = useState("");
  const [message, setMessage] = useState("");
  const router = useRouter();
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setMessage(
      pin !== confirmation
        ? "Hai mã PIN không khớp."
        : "Biểu mẫu PIN đã hợp lệ. Chức năng lưu PIN sẽ kết nối Auth Service; bản mẫu không lưu mã PIN.",
    );
  }
  return (
    <AuthFrame
      title={setup ? "Thiết lập mã PIN cá nhân" : "Đăng nhập nhanh POS"}
      description={
        setup
          ? "Thiết lập mã PIN 6 chữ số để mở khóa nhanh tại quầy."
          : "Chọn tài khoản để chuyển ca hoặc mở khóa phiên làm việc."
      }
    >
      {setup ? (
        <form className="auth-form" onSubmit={submit}>
          <Field
            label="Mã PIN cá nhân"
            type="password"
            inputMode="numeric"
            pattern="[0-9]{6}"
            maxLength={6}
            value={pin}
            onChange={(e) => setPin(e.target.value.replace(/\D/g, ""))}
            required
          />
          <Field
            label="Xác nhận mã PIN"
            type="password"
            inputMode="numeric"
            pattern="[0-9]{6}"
            maxLength={6}
            value={confirmation}
            onChange={(e) => setConfirmation(e.target.value.replace(/\D/g, ""))}
            required
          />
          <Button className="button-full">Lưu mã PIN</Button>
        </form>
      ) : (
        <div className="stack">
          <label className="field">
            Tài khoản được chọn
            <select
              value={selected}
              onChange={(e) => {
                setSelected(e.target.value);
                setPin("");
                setMessage("");
              }}
            >
              {staff
                .filter((person) => person.active)
                .map((person) => (
                  <option key={person.id} value={person.id}>
                    {person.name} · {ROLE_LABELS[person.role]}
                  </option>
                ))}
            </select>
          </label>
          <span className="subtle">Nhập mã PIN cá nhân</span>
          <div
            className="pin-dots"
            role="status"
            aria-label={`Đã nhập ${pin.length} trên 6 chữ số`}
          >
            {Array.from({ length: 6 }, (_, i) => (
              <i key={i} className={i < pin.length ? "filled" : ""} />
            ))}
          </div>
          <input
            className="sr-only"
            aria-label="Mã PIN"
            inputMode="numeric"
            value={pin}
            onChange={(e) =>
              setPin(e.target.value.replace(/\D/g, "").slice(0, 6))
            }
          />
          <div className="numpad">
            {["1", "2", "3", "4", "5", "6", "7", "8", "9", "Xóa", "0", "⌫"].map(
              (key) => (
                <button
                  key={key}
                  aria-label={key === "⌫" ? "Xóa ký tự cuối" : key}
                  onClick={() =>
                    setPin((value) =>
                      key === "Xóa"
                        ? ""
                        : key === "⌫"
                          ? value.slice(0, -1)
                          : (value + key).slice(0, 6),
                    )
                  }
                >
                  {key}
                </button>
              ),
            )}
          </div>
          <Button
            disabled={pin.length !== 6}
            onClick={() =>
              setMessage(
                "Đã nhập đủ 6 chữ số. Xác thực PIN thật sẽ hoạt động khi có Auth Service.",
              )
            }
          >
            Mở khóa
          </Button>
          <Button
            variant="secondary"
            onClick={() => {
              const person = staff.find((item) => item.id === selected);
              setRole(person?.role ?? "cashier");
              router.push(person?.role === "stock" ? "/inventory" : "/sales");
            }}
          >
            Xem thử giao diện theo tài khoản
          </Button>
        </div>
      )}
      {message && (
        <p role="status" className="form-note">
          {message}
        </p>
      )}
      <Link href="/login" className="text-link auth-bottom">
        ← Đăng nhập bằng mật khẩu
      </Link>
    </AuthFrame>
  );
}
export function DemoScreen() {
  const { setRole } = useDemo();
  const router = useRouter();
  const roles: Role[] = ["owner", "manager", "cashier", "stock", "admin"];
  return (
    <AuthFrame
      title="Khám phá RagPOS"
      description="Chọn vai trò để xem thử giao diện với dữ liệu mẫu."
      wide
    >
      <div className="demo-grid">
        {roles.map((role) => (
          <button
            key={role}
            onClick={() => {
              setRole(role);
              router.push(
                role === "admin"
                  ? "/admin"
                  : role === "cashier"
                    ? "/sales"
                    : role === "stock"
                      ? "/inventory"
                      : "/overview",
              );
            }}
          >
            <strong>{ROLE_LABELS[role]}</strong>
            <small>
              {role === "admin"
                ? "Quản lý hộ kinh doanh"
                : role === "cashier"
                  ? "Bán hàng và hóa đơn"
                  : role === "stock"
                    ? "Quản lý tồn kho"
                    : "Tổng quan và quản lý kinh doanh"}
            </small>
          </button>
        ))}
      </div>
      <p className="form-note">
        Đây là bản xem thử giao diện, không xác thực tài khoản và không tạo giao
        dịch thật. Dữ liệu thay đổi trong bộ nhớ sẽ trở về mẫu khi tải lại
        trang.
      </p>
      <Link href="/login" className="text-link auth-bottom">
        ← Về đăng nhập
      </Link>
    </AuthFrame>
  );
}
export function ChangePasswordScreen() {
  const [error, setError] = useState("");
  const { notify } = useDemo();
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    if (data.get("current") === data.get("password")) {
      setError("Mật khẩu mới phải khác mật khẩu hiện tại.");
      return;
    }
    if (data.get("password") !== data.get("confirmation")) {
      setError("Mật khẩu xác nhận không khớp.");
      return;
    }
    setError("");
    event.currentTarget.reset();
    notify(
      "Biểu mẫu hợp lệ. Thay đổi mật khẩu và thu hồi phiên sẽ được Auth Service xử lý khi tích hợp.",
    );
  }
  return (
    <section className="panel" style={{ maxWidth: 640 }}>
      <div className="panel-heading">
        <h2>Đổi mật khẩu</h2>
      </div>
      <form className="panel-body auth-form" onSubmit={submit}>
        <PasswordField label="Mật khẩu hiện tại" name="current" />
        <PasswordField
          label="Mật khẩu mới"
          minLength={8}
          autoComplete="new-password"
        />
        <PasswordField
          label="Xác nhận mật khẩu mới"
          name="confirmation"
          minLength={8}
          autoComplete="new-password"
        />
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <p className="form-note">
          Khi kết nối hệ thống thật, đổi mật khẩu thành công sẽ đăng xuất các
          phiên đang hoạt động.
        </p>
        <Button>Xác nhận đổi mật khẩu</Button>
      </form>
    </section>
  );
}
