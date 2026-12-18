"use client";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import {
  Suspense,
  useEffect,
  useId,
  useState,
  type FormEvent,
  type ReactNode,
} from "react";
import { Brand, Button, Field, Icon } from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { api, errorMessage, fieldErrors } from "@/lib/api";
import {
  homeFor,
  ROLE_LABELS,
  type AuthSessionResponse,
  type MessageResponse,
  type PosStaff,
  type RegisterResponse,
  type UserProfile,
} from "@/types/auth";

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
  error,
}: {
  label?: string;
  name?: string;
  autoComplete?: string;
  minLength?: number;
  error?: string;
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
          aria-invalid={Boolean(error)}
        />
        <button
          type="button"
          className="icon-button"
          aria-label={visible ? `Ẩn ${label.toLowerCase()}` : `Hiện ${label.toLowerCase()}`}
          aria-pressed={visible}
          onClick={() => setVisible(!visible)}
        >
          <Icon name="eye" />
        </button>
      </div>
      {error && <span className="field-error">{error}</span>}
    </div>
  );
}

/** Where to send a user right after a session is established. */
function nextRouteFor(user: UserProfile): string {
  if (user.mustChangePassword) return "/account/change-password";
  if (user.mustSetupPin) return "/setup-pin";
  const next = typeof window !== "undefined" ? new URLSearchParams(window.location.search).get("next") : null;
  if (next && next.startsWith("/") && !next.startsWith("//")) return next;
  return homeFor(user.role);
}

export function LoginScreen() {
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const { setUser } = useSession();
  const router = useRouter();

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const identifier = String(data.get("login") ?? "").trim();
    if (!/^\S+@\S+\.\S+$/.test(identifier) && !/^\+?[\d\s]{9,15}$/.test(identifier)) {
      setError("Vui lòng nhập email hoặc số điện thoại hợp lệ.");
      return;
    }
    setBusy(true);
    setError("");
    setFields({});
    try {
      const tenantCode = String(data.get("tenant") ?? "").trim();
      const result = await api.post<AuthSessionResponse>("/api/auth/login", {
        tenantCode: tenantCode || null,
        identifier,
        password: String(data.get("password") ?? ""),
      });
      setUser(result.user);
      router.replace(nextRouteFor(result.user));
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthFrame title="Đăng nhập vào RagPOS" description="Quản lý kinh doanh trong một không gian.">
      <form className="auth-form" onSubmit={submit}>
        <Field
          label="Mã số thuế hộ kinh doanh (nếu có)"
          name="tenant"
          placeholder="Bỏ trống nếu đăng nhập bằng email/SĐT duy nhất"
          autoComplete="organization"
          error={fields.tenantCode}
        />
        <Field
          label="Email hoặc số điện thoại"
          name="login"
          placeholder="Nhập địa chỉ email hoặc số điện thoại"
          autoComplete="username"
          required
          error={fields.identifier}
        />
        <PasswordField error={fields.password} />
        <div className="auth-helper">
          <Link className="text-link" href="/forgot-password">
            Quên mật khẩu?
          </Link>
        </div>
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        <Button className="button-full" disabled={busy}>
          {busy ? "Đang đăng nhập…" : "Đăng nhập"}
        </Button>
      </form>
      <div className="row security-note">
        <Icon name="lock" size={16} />
        Thông tin của bạn được bảo mật an toàn
      </div>
      <div className="auth-bottom stack">
        <Link className="text-link" href="/register">
          Chưa có tài khoản? Đăng ký mở gian hàng
        </Link>
        <Link className="text-link muted" href="/pin">
          Đăng nhập nhanh bằng mã PIN tại quầy →
        </Link>
      </div>
    </AuthFrame>
  );
}

export function RegisterScreen() {
  const [done, setDone] = useState<RegisterResponse | null>(null);
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const phone = String(data.get("phone"));
    const taxCode = String(data.get("tax"));
    if (!/^\+?[\d\s]{9,15}$/.test(phone)) {
      setError("Số điện thoại chưa hợp lệ.");
      return;
    }
    if (!/^\d{10}(?:-?\d{3})?$/.test(taxCode)) {
      setError("Mã số thuế cần có 10 hoặc 13 chữ số.");
      return;
    }
    if (data.get("password") !== data.get("confirmPassword")) {
      setError("Mật khẩu xác nhận không khớp.");
      return;
    }
    setBusy(true);
    setError("");
    setFields({});
    try {
      const result = await api.post<RegisterResponse>("/api/auth/register", {
        businessName: String(data.get("storeName")).trim(),
        fullName: String(data.get("owner")).trim(),
        phone,
        email: String(data.get("email")).trim(),
        taxCode,
        address: String(data.get("address")).trim(),
        password: String(data.get("password")),
        confirmPassword: String(data.get("confirmPassword")),
      });
      setDone(result);
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthFrame
      title="RagPOS - Mở gian hàng"
      description="Đăng ký tài khoản Chủ hộ và khởi tạo hộ kinh doanh."
      wide
    >
      {done ? (
        <div className="stack">
          <p role="status" className="form-success">
            {done.message} Hộ kinh doanh <strong>{done.businessName}</strong> (MST {done.taxCode}) đang ở
            trạng thái {done.status === "PENDING" ? "chờ Admin hệ thống phê duyệt" : done.status}.
          </p>
          <Link className="button button-primary" href="/login">
            Quay lại đăng nhập
          </Link>
        </div>
      ) : (
        <form className="auth-form" onSubmit={submit}>
          <Field
            label="Tên hộ kinh doanh / Thương hiệu"
            name="storeName"
            placeholder="Nhập tên hộ kinh doanh"
            required
            error={fields.businessName}
          />
          <Field
            label="Họ và tên Chủ hộ"
            name="owner"
            placeholder="Nhập họ và tên Chủ hộ"
            autoComplete="name"
            required
            error={fields.fullName}
          />
          <div className="form-grid">
            <Field
              label="Số điện thoại"
              name="phone"
              type="tel"
              placeholder="Nhập số điện thoại"
              autoComplete="tel"
              required
              error={fields.phone}
            />
            <Field
              label="Email"
              name="email"
              type="email"
              placeholder="Nhập email"
              autoComplete="email"
              required
              error={fields.email}
            />
          </div>
          <div className="form-grid">
            <PasswordField autoComplete="new-password" minLength={8} error={fields.password} />
            <PasswordField
              label="Xác nhận mật khẩu"
              name="confirmPassword"
              autoComplete="new-password"
              minLength={8}
              error={fields.confirmPassword}
            />
          </div>
          <Field
            label="Mã số thuế"
            name="tax"
            placeholder="Nhập mã số thuế hộ kinh doanh"
            inputMode="numeric"
            required
            error={fields.taxCode}
          />
          <Field
            label="Địa chỉ hộ kinh doanh"
            name="address"
            placeholder="Nhập địa chỉ đầy đủ"
            autoComplete="street-address"
            required
            error={fields.address}
          />
          {error && (
            <p role="alert" className="form-error">
              {error}
            </p>
          )}
          <Button className="button-full" disabled={busy}>
            {busy ? "Đang gửi…" : "Đăng ký hệ thống"}
          </Button>
          <p className="subtle">
            Sau khi đăng ký, hộ kinh doanh chờ Admin hệ thống phê duyệt trước khi hoạt động.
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
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const identifier = String(new FormData(event.currentTarget).get("login") ?? "").trim();
    setBusy(true);
    setError("");
    try {
      await api.post<MessageResponse>("/api/auth/password/forgot", { identifier });
      router.push(`/reset-password?identifier=${encodeURIComponent(identifier)}`);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthFrame
      title="Quên mật khẩu"
      description="Nhập email hoặc số điện thoại đã đăng ký của Chủ hộ để nhận mã OTP."
    >
      <form className="auth-form" onSubmit={submit}>
        <Field
          label="Email hoặc số điện thoại"
          name="login"
          placeholder="Nhập email hoặc số điện thoại"
          required
        />
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        <Button className="button-full" disabled={busy}>
          {busy ? "Đang gửi…" : "Gửi yêu cầu"}
        </Button>
        <p className="form-note">
          Mã OTP dùng một lần và có thời hạn. Nhân viên và Quản lý quên mật khẩu cần liên hệ Chủ hộ hoặc
          Quản lý để được cấp lại.
        </p>
      </form>
      <Link href="/login" className="text-link auth-bottom">
        ← Quay lại đăng nhập
      </Link>
    </AuthFrame>
  );
}

export function ResetPasswordScreen() {
  return (
    <Suspense fallback={null}>
      <ResetPasswordForm />
    </Suspense>
  );
}

function ResetPasswordForm() {
  const params = useSearchParams();
  const [identifier, setIdentifier] = useState(() => params.get("identifier") ?? "");
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [done, setDone] = useState("");
  const [busy, setBusy] = useState(false);
  const { notify } = useSession();

  async function resend() {
    if (!identifier) {
      setError("Vui lòng nhập email hoặc số điện thoại trước khi gửi lại mã.");
      return;
    }
    try {
      const res = await api.post<MessageResponse>("/api/auth/password/forgot", { identifier });
      notify(res.message);
    } catch (err) {
      setError(errorMessage(err));
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    if (!/^\d{6}$/.test(String(data.get("otp")))) {
      setError("Mã OTP gồm 6 chữ số.");
      return;
    }
    if (data.get("password") !== data.get("confirmation")) {
      setError("Mật khẩu xác nhận không khớp.");
      return;
    }
    setBusy(true);
    setError("");
    setFields({});
    try {
      const res = await api.post<MessageResponse>("/api/auth/password/reset", {
        identifier,
        otp: String(data.get("otp")),
        newPassword: String(data.get("password")),
        confirmNewPassword: String(data.get("confirmation")),
      });
      setDone(res.message);
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthFrame
      title="Xác thực và đặt lại mật khẩu"
      description="Nhập OTP nhận được và tạo mật khẩu mới cho tài khoản."
    >
      {done ? (
        <div className="stack">
          <p className="form-success" role="status">
            {done}
          </p>
          <Link href="/login" className="button button-primary">
            Quay lại đăng nhập
          </Link>
        </div>
      ) : (
        <form className="auth-form" onSubmit={submit}>
          <Field
            label="Email hoặc số điện thoại"
            name="identifier"
            value={identifier}
            onChange={(e) => setIdentifier(e.target.value)}
            required
            error={fields.identifier}
          />
          <Field
            label="Mã OTP"
            name="otp"
            placeholder="Nhập mã xác thực"
            inputMode="numeric"
            maxLength={6}
            autoComplete="one-time-code"
            required
            error={fields.otp}
          />
          <button type="button" className="text-link auth-helper" onClick={resend}>
            Chưa nhận được mã? Gửi lại mã
          </button>
          <PasswordField
            label="Mật khẩu mới"
            autoComplete="new-password"
            minLength={8}
            error={fields.newPassword}
          />
          <PasswordField
            label="Xác nhận mật khẩu mới"
            name="confirmation"
            autoComplete="new-password"
            minLength={8}
            error={fields.confirmNewPassword}
          />
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <p className="subtle">
            Mật khẩu mới phải đạt chính sách bảo mật của hệ thống và không trùng mật khẩu đã dùng gần đây.
          </p>
          <Button className="button-full" disabled={busy}>
            {busy ? "Đang xử lý…" : "Xác nhận đặt lại mật khẩu"}
          </Button>
        </form>
      )}
    </AuthFrame>
  );
}

const PIN_KEYS = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "Xóa", "0", "⌫"];

export function PinScreen({ setup = false }: { setup?: boolean }) {
  const { user, setUser, loading } = useSession();
  const [staff, setStaff] = useState<PosStaff[]>([]);
  const [selected, setSelected] = useState("");
  const [pin, setPin] = useState("");
  const [confirmation, setConfirmation] = useState("");
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const router = useRouter();

  useEffect(() => {
    if (setup || loading || !user) return;
    api
      .get<PosStaff[]>("/api/auth/pos/staff")
      .then((list) => {
        setStaff(list);
        if (list.length && !selected) setSelected(list[0].userId);
      })
      .catch((err) => setError(errorMessage(err)));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [setup, loading, user]);

  async function savePin(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pin !== confirmation) {
      setError("Hai mã PIN không khớp.");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const res = await api.post<{ message: string; user: UserProfile }>("/api/auth/pin/setup", {
        pin,
        confirmPin: confirmation,
      });
      setUser(res.user);
      setMessage(res.message);
      router.replace(homeFor(res.user.role));
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  async function unlock() {
    const person = staff.find((item) => item.userId === selected);
    if (!person || !user?.tenantId) return;
    setBusy(true);
    setError("");
    try {
      const result = await api.post<AuthSessionResponse>("/api/auth/login/pin", {
        tenantId: user.tenantId,
        userId: person.userId,
        pin,
      });
      setUser(result.user);
      router.replace(nextRouteFor(result.user));
    } catch (err) {
      setError(errorMessage(err));
      setPin("");
    } finally {
      setBusy(false);
    }
  }

  const selectedStaff = staff.find((item) => item.userId === selected);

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
        <form className="auth-form" onSubmit={savePin}>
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
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <Button className="button-full" disabled={busy || pin.length !== 6}>
            {busy ? "Đang lưu…" : "Lưu mã PIN"}
          </Button>
        </form>
      ) : !user && !loading ? (
        <div className="stack">
          <p className="form-note">
            Đăng nhập nhanh bằng PIN chỉ dùng để chuyển ca trên máy đã có phiên làm việc. Vui lòng đăng
            nhập bằng mật khẩu trước.
          </p>
          <Link href="/login" className="button button-primary">
            Đăng nhập bằng mật khẩu
          </Link>
        </div>
      ) : (
        <div className="stack">
          <label className="field">
            Tài khoản được chọn
            <select
              value={selected}
              onChange={(e) => {
                setSelected(e.target.value);
                setPin("");
                setError("");
              }}
            >
              {staff.map((person) => (
                <option key={person.userId} value={person.userId}>
                  {person.fullName} · {ROLE_LABELS[person.role]}
                  {person.pinLocked ? " · PIN bị khóa" : !person.pinConfigured ? " · chưa có PIN" : ""}
                </option>
              ))}
            </select>
          </label>
          {selectedStaff && !selectedStaff.pinConfigured && (
            <p className="form-note">Tài khoản này chưa thiết lập PIN. Đăng nhập bằng mật khẩu rồi vào Thiết lập PIN.</p>
          )}
          <span className="subtle">Nhập mã PIN cá nhân</span>
          <div className="pin-dots" role="status" aria-label={`Đã nhập ${pin.length} trên 6 chữ số`}>
            {Array.from({ length: 6 }, (_, i) => (
              <i key={i} className={i < pin.length ? "filled" : ""} />
            ))}
          </div>
          <input
            className="sr-only"
            aria-label="Mã PIN"
            inputMode="numeric"
            value={pin}
            onChange={(e) => setPin(e.target.value.replace(/\D/g, "").slice(0, 6))}
          />
          <div className="numpad">
            {PIN_KEYS.map((key) => (
              <button
                key={key}
                type="button"
                aria-label={key === "⌫" ? "Xóa ký tự cuối" : key}
                onClick={() =>
                  setPin((value) =>
                    key === "Xóa" ? "" : key === "⌫" ? value.slice(0, -1) : (value + key).slice(0, 6),
                  )
                }
              >
                {key}
              </button>
            ))}
          </div>
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <Button disabled={busy || pin.length !== 6 || !selected} onClick={unlock}>
            {busy ? "Đang xác thực…" : "Mở khóa"}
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

export function ChangePasswordScreen() {
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const { user, setUser, notify } = useSession();
  const router = useRouter();

  async function submit(event: FormEvent<HTMLFormElement>) {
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
    setBusy(true);
    setError("");
    setFields({});
    try {
      const res = await api.post<MessageResponse>(
        "/api/auth/password/change",
        {
          currentPassword: String(data.get("current")),
          newPassword: String(data.get("password")),
          confirmNewPassword: String(data.get("confirmation")),
        },
        { noRefresh: true },
      );
      notify(res.message);
      setUser(null);
      router.replace("/login");
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="panel" style={{ maxWidth: 640 }}>
      <div className="panel-heading">
        <h2>Đổi mật khẩu</h2>
      </div>
      <form className="panel-body auth-form" onSubmit={submit}>
        {user?.mustChangePassword && (
          <p className="form-note" role="status">
            Bạn đang dùng mật khẩu được cấp. Hãy đổi mật khẩu trước khi vào các chức năng nghiệp vụ.
          </p>
        )}
        <PasswordField label="Mật khẩu hiện tại" name="current" error={fields.currentPassword} />
        <PasswordField
          label="Mật khẩu mới"
          minLength={8}
          autoComplete="new-password"
          error={fields.newPassword}
        />
        <PasswordField
          label="Xác nhận mật khẩu mới"
          name="confirmation"
          minLength={8}
          autoComplete="new-password"
          error={fields.confirmNewPassword}
        />
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <p className="form-note">Đổi mật khẩu thành công sẽ đăng xuất mọi phiên đang hoạt động.</p>
        <Button disabled={busy}>{busy ? "Đang xử lý…" : "Xác nhận đổi mật khẩu"}</Button>
      </form>
    </section>
  );
}
