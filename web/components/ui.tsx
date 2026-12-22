"use client";
import Image from "next/image";
import {
  useEffect,
  useId,
  useRef,
  type ReactNode,
  type ButtonHTMLAttributes,
  type InputHTMLAttributes,
} from "react";
const ICONS = {
  logo: "00",
  eye: "01",
  lock: "02",
  overview: "26",
  cart: "07",
  box: "08",
  report: "09",
  law: "10",
  users: "11",
  chevron: "16",
  bell: "14",
  calendar: "17",
  money: "18",
  receipt: "19",
  plus: "32",
  search: "33",
  product: "35",
  minus: "36",
  add: "37",
  trash: "38",
  note: "39",
  payment: "40",
  download: "71",
  send: "87",
  admin: "91",
  settings: "118",
  logout: "119",
};
export type IconName = keyof typeof ICONS;
export function Icon({
  name,
  size = 18,
  className = "",
}: {
  name: IconName;
  size?: number;
  className?: string;
}) {
  return (
    <Image
      src={`/icons/figma-${ICONS[name]}.svg`}
      alt=""
      aria-hidden="true"
      width={size}
      height={size}
      className={`icon ${className}`}
      unoptimized
    />
  );
}
export function Brand() {
  return (
    <div className="brand">
      <span className="brand-mark">
        <Icon name="logo" size={20} />
      </span>
      <span>RagPOS</span>
    </div>
  );
}
export function Button({
  children,
  variant = "primary",
  className = "",
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "primary" | "secondary" | "danger" | "ghost";
}) {
  return (
    <button className={`button button-${variant} ${className}`} {...props}>
      {children}
    </button>
  );
}
export function Field({
  label,
  error,
  ...props
}: InputHTMLAttributes<HTMLInputElement> & { label: string; error?: string }) {
  const id = useId();
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        aria-invalid={Boolean(error)}
        aria-describedby={error ? `${id}-error` : undefined}
        {...props}
      />
      {error && (
        <span id={`${id}-error`} className="field-error">
          {error}
        </span>
      )}
    </div>
  );
}
export type BadgeTone = "green" | "amber" | "red" | "gray" | "blue" | "orange" | "purple" | "pink";
export function Badge({
  children,
  tone = "green",
}: {
  children: ReactNode;
  tone?: BadgeTone;
}) {
  return <span className={`badge badge-${tone}`}>{children}</span>;
}
export function PageHeading({
  title,
  description,
  actions,
}: {
  title: string;
  description: string;
  actions?: ReactNode;
}) {
  return (
    <div className="page-heading">
      <div>
        <h1>{title}</h1>
        <p>{description}</p>
      </div>
      {actions && <div className="row wrap">{actions}</div>}
    </div>
  );
}
export function EmptyState({
  text = "Không có dữ liệu phù hợp.",
  action,
}: {
  text?: string;
  action?: ReactNode;
}) {
  return (
    <div className="empty-state">
      <Icon name="box" size={32} />
      <p>{text}</p>
      {action}
    </div>
  );
}
export function SearchInput({
  value,
  onChange,
  placeholder,
}: {
  value: string;
  onChange: (value: string) => void;
  placeholder: string;
}) {
  return (
    <div className="search-input">
      <Icon name="search" />
      <input
        aria-label={placeholder}
        placeholder={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
    </div>
  );
}
export function Modal({
  title,
  children,
  onClose,
  wide = false,
  drawer = false,
}: {
  title: string;
  children: ReactNode;
  onClose: () => void;
  wide?: boolean;
  drawer?: boolean;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const closeRef = useRef(onClose);
  const titleId = useId();
  useEffect(() => {
    closeRef.current = onClose;
  });
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    const overflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    const focusables = () =>
      [
        ...(ref.current?.querySelectorAll<HTMLElement>(
          'button, [href], input, select, textarea, [tabindex="0"]',
        ) ?? []),
      ].filter((el) => !el.hasAttribute("disabled"));
    focusables()[0]?.focus();
    const listener = (event: KeyboardEvent) => {
      if (event.key === "Escape") closeRef.current();
      if (event.key !== "Tab") return;
      const nodes = focusables();
      const first = nodes[0],
        last = nodes.at(-1);
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last?.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first?.focus();
      }
    };
    document.addEventListener("keydown", listener);
    return () => {
      document.body.style.overflow = overflow;
      document.removeEventListener("keydown", listener);
      previous?.focus();
    };
  }, []);
  return (
    <div
      className={`modal-backdrop ${drawer ? "drawer-backdrop" : ""}`}
      onClick={onClose}
    >
      <div
        ref={ref}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        className={`modal ${wide ? "modal-wide" : ""} ${drawer ? "drawer" : ""}`}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="modal-heading">
          <h2 id={titleId}>{title}</h2>
          <button
            className="icon-button close-button"
            aria-label="Đóng"
            onClick={onClose}
          >
            ×
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}
export function StatCard({
  label,
  value,
  note,
  icon,
}: {
  label: string;
  value: string;
  note: string;
  icon?: IconName;
}) {
  return (
    <section className="stat-card">
      <div className="row between">
        <span className="muted">{label}</span>
        {icon && <Icon name={icon} />}
      </div>
      <strong>{value}</strong>
      <small>{note}</small>
    </section>
  );
}
export function Table({
  children,
  zebra = false,
  maxHeight,
  className = "",
}: {
  children: ReactNode;
  zebra?: boolean;
  /** Giới hạn chiều cao: bảng cuộn dọc và header dính ở trên. */
  maxHeight?: number | string;
  className?: string;
}) {
  return (
    <div
      className={maxHeight ? "table-scroll table-limited" : "table-scroll"}
      style={maxHeight ? { maxHeight } : undefined}
    >
      <table
        className={[
          zebra && "table-zebra",
          maxHeight && "table-sticky",
          className,
        ]
          .filter(Boolean)
          .join(" ")}
      >
        {children}
      </table>
    </div>
  );
}
export function Skeleton({
  width = "100%",
  height = 14,
  lines = 1,
  className = "",
}: {
  width?: number | string;
  height?: number | string;
  lines?: number;
  className?: string;
}) {
  if (lines > 1) {
    return (
      <div className={`skeleton-stack ${className}`} aria-hidden="true">
        {Array.from({ length: lines }, (_, i) => (
          <span
            key={i}
            className="skeleton"
            style={{ width: i === lines - 1 ? "60%" : width, height }}
          />
        ))}
      </div>
    );
  }
  return (
    <span
      className={`skeleton ${className}`}
      style={{ width, height }}
      aria-hidden="true"
    />
  );
}
export function ConfirmDialog({
  title,
  message,
  confirmLabel = "Xác nhận",
  cancelLabel = "Hủy",
  danger = false,
  busy = false,
  onConfirm,
  onCancel,
}: {
  title: string;
  message: ReactNode;
  confirmLabel?: string;
  cancelLabel?: string;
  danger?: boolean;
  busy?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  return (
    <Modal title={title} onClose={onCancel}>
      <p className="confirm-message">{message}</p>
      <div className="form-actions">
        <Button variant="secondary" onClick={onCancel} disabled={busy}>
          {cancelLabel}
        </Button>
        <Button
          variant={danger ? "danger" : "primary"}
          onClick={onConfirm}
          disabled={busy}
        >
          {confirmLabel}
        </Button>
      </div>
    </Modal>
  );
}
function BackspaceIcon() {
  return (
    <svg
      width="22"
      height="22"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d="M21 4H8l-7 8 7 8h13a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2z" />
      <path d="m18 9-6 6M12 9l6 6" />
    </svg>
  );
}
export function Numpad({
  onDigit,
  onDelete,
  onClear,
  clearLabel = "Xóa",
  disabled = false,
}: {
  onDigit: (digit: string) => void;
  onDelete: () => void;
  onClear?: () => void;
  clearLabel?: string;
  disabled?: boolean;
}) {
  const digits = ["1", "2", "3", "4", "5", "6", "7", "8", "9"];
  return (
    <div className="numpad">
      {digits.map((digit) => (
        <button
          key={digit}
          type="button"
          disabled={disabled}
          onClick={() => onDigit(digit)}
        >
          {digit}
        </button>
      ))}
      {onClear ? (
        <button type="button" disabled={disabled} onClick={onClear}>
          {clearLabel}
        </button>
      ) : (
        <span aria-hidden="true" />
      )}
      <button type="button" disabled={disabled} onClick={() => onDigit("0")}>
        0
      </button>
      <button
        type="button"
        aria-label="Xóa ký tự cuối"
        disabled={disabled}
        onClick={onDelete}
      >
        <BackspaceIcon />
      </button>
    </div>
  );
}
const STATUS: Record<string, { label: string; tone: BadgeTone }> = {
  completed: { label: "Hoàn tất", tone: "green" },
  cancelled: { label: "Đã hủy", tone: "gray" },
  pending: { label: "Chờ phê duyệt", tone: "amber" },
  approved: { label: "Đã duyệt", tone: "green" },
  rejected: { label: "Đã từ chối", tone: "red" },
  active: { label: "Hoạt động", tone: "green" },
  inactive: { label: "Ngưng hoạt động", tone: "gray" },
  locked: { label: "Bị khóa", tone: "red" },
  cash: { label: "Tiền mặt", tone: "gray" },
  qr: { label: "QR", tone: "blue" },
  paid: { label: "Đã thanh toán", tone: "green" },
  unpaid: { label: "Chưa thanh toán", tone: "amber" },
  refunded: { label: "Đã hoàn tiền", tone: "blue" },
  available: { label: "Còn hàng", tone: "green" },
  low: { label: "Sắp hết hàng", tone: "amber" },
  empty: { label: "Hết hàng", tone: "red" },
};
export type Status = keyof typeof STATUS;
export function StatusBadge({
  status,
  label,
}: {
  status: Status;
  /** Ghi đè nhãn mặc định khi ngữ cảnh cần cụ thể hơn. */
  label?: string;
}) {
  const entry = STATUS[status] ?? { label: status, tone: "gray" as const };
  return <Badge tone={entry.tone}>{label ?? entry.label}</Badge>;
}
