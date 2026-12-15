"use client";
import Link from "next/link";
import { useCallback, useEffect, useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  ConfirmDialog,
  EmptyState,
  Field,
  Modal,
  PageHeading,
  SearchInput,
  Skeleton,
  StatusBadge,
  Table,
} from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { errorMessage, fieldErrors } from "@/lib/api";
import { normalizeText } from "@/lib/format";
import {
  manageableRoles,
  ROLE_LABELS,
  type AuditEntry,
  type PermissionCatalogEntry,
  type PermissionEffect,
  type PolicyView,
  type RoleCode,
  type StaffDetail,
  type StaffView,
  type TenantAdminView,
  type TenantStatus,
  type UserStatus,
} from "@/types/auth";
import { managementApi } from "./api";

// ---------------------------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------------------------

/** Loads `load()` once per identity and exposes a manual reload; state is only touched after await. */
function useLoader<T>(load: () => Promise<T>) {
  const [data, setData] = useState<T | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const reload = useCallback(async () => {
    try {
      const result = await load();
      setData(result);
      setError("");
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [load]);
  useEffect(() => {
    let cancelled = false;
    load()
      .then((result) => {
        if (cancelled) return;
        setData(result);
        setError("");
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [load]);
  return { data, loading, error, reload };
}

function formatDateTime(value: string | null | undefined) {
  if (!value) return "—";
  return new Date(value).toLocaleString("vi-VN", { dateStyle: "short", timeStyle: "short" });
}

function formatDay(value: string | null | undefined) {
  if (!value) return "—";
  return new Date(value).toLocaleDateString("vi-VN");
}

const USER_STATUS: Record<UserStatus, { status: "active" | "locked" | "inactive"; label?: string }> = {
  ACTIVE: { status: "active" },
  LOCKED: { status: "locked" },
  DISABLED: { status: "inactive", label: "Ngừng hoạt động" },
};

const TENANT_STATUS: Record<TenantStatus, { status: "active" | "pending" | "locked" | "inactive"; label: string }> = {
  ACTIVE: { status: "active", label: "Đang hoạt động" },
  PENDING: { status: "pending", label: "Chờ Admin phê duyệt" },
  LOCKED: { status: "locked", label: "Bị khóa" },
  EXPIRED: { status: "inactive", label: "Hết hạn dịch vụ" },
};

function LoadingRows({ columns }: { columns: number }) {
  return (
    <tbody>
      {[0, 1, 2].map((row) => (
        <tr key={row}>
          <td colSpan={columns}>
            <Skeleton height={18} />
          </td>
        </tr>
      ))}
    </tbody>
  );
}

function PersonnelTabs({ current }: { current: "staff" | "stores" | "audit" }) {
  const { hasPermission } = useSession();
  return (
    <div className="tabs">
      <Link className={current === "staff" ? "selected" : ""} href="/staff">
        Danh sách nhân viên
      </Link>
      <Link className={current === "stores" ? "selected" : ""} href="/stores">
        Hộ kinh doanh
      </Link>
      {hasPermission("audit.view.tenant") && (
        <Link className={current === "audit" ? "selected" : ""} href="/staff/audit">
          Nhật ký bảo mật
        </Link>
      )}
    </div>
  );
}

// ---------------------------------------------------------------------------------------------
// Staff
// ---------------------------------------------------------------------------------------------

type StaffDialog =
  | { kind: "add" }
  | { kind: "edit"; staff: StaffView }
  | { kind: "permissions"; staff: StaffView }
  | { kind: "reset-password"; staff: StaffView }
  | { kind: "confirm"; staff: StaffView; action: "lock" | "unlock" | "disable" | "reset-pin" };

const CONFIRM_TEXT = {
  lock: {
    title: "Khóa tài khoản",
    message: "Nhân sự sẽ bị đăng xuất khỏi mọi thiết bị và không thể đăng nhập cho đến khi được mở khóa.",
    confirmLabel: "Khóa",
    danger: true,
  },
  unlock: {
    title: "Mở khóa tài khoản",
    message: "Đặt lại số lần nhập sai và cho phép nhân sự đăng nhập trở lại.",
    confirmLabel: "Mở khóa",
    danger: false,
  },
  disable: {
    title: "Ngừng hoạt động tài khoản",
    message:
      "Tài khoản bị ngừng hoạt động vĩnh viễn để giữ khả năng truy vết giao dịch; mọi phiên đăng nhập bị thu hồi. Không thể hoàn tác.",
    confirmLabel: "Ngừng hoạt động",
    danger: true,
  },
  "reset-pin": {
    title: "Cấp lại mã PIN",
    message: "Xóa mã PIN hiện tại. Nhân sự phải thiết lập PIN 6 chữ số mới khi vào ca.",
    confirmLabel: "Cấp lại PIN",
    danger: false,
  },
} as const;

export function StaffScreen({ supportOnly = false }: { supportOnly?: boolean }) {
  const { user, hasPermission, notify } = useSession();
  const load = useCallback(() => managementApi.listStaff(), []);
  const { data: staff, loading, error, reload } = useLoader(load);
  const [search, setSearch] = useState("");
  const [roleFilter, setRoleFilter] = useState("");
  const [dialog, setDialog] = useState<StaffDialog | null>(null);
  const [busy, setBusy] = useState(false);

  const roles = manageableRoles(user?.role ?? "SALES_STAFF");
  const canManage = (person: StaffView) => roles.includes(person.role);
  const matches = (staff ?? []).filter(
    (person) =>
      normalizeText(`${person.fullName} ${person.email ?? ""} ${person.phone ?? ""}`).includes(normalizeText(search)) &&
      (!roleFilter || person.role === roleFilter),
  );

  async function runConfirm(person: StaffView, action: "lock" | "unlock" | "disable" | "reset-pin") {
    setBusy(true);
    try {
      if (action === "lock") await managementApi.lockStaff(person.userId);
      else if (action === "disable") await managementApi.disableStaff(person.userId);
      else if (action === "unlock") notify((await managementApi.unlockStaff(person.userId)).message);
      else notify((await managementApi.resetStaffPin(person.userId)).message);
      if (action === "lock" || action === "disable") {
        notify(action === "lock" ? "Đã khóa tài khoản và thu hồi phiên đăng nhập." : "Đã ngừng hoạt động tài khoản.");
      }
      setDialog(null);
      await reload();
    } catch (err) {
      notify(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  const columns = 6;
  return (
    <>
      <PageHeading
        title={supportOnly ? "Hỗ trợ tài khoản nhân viên" : "Nhân sự"}
        description={
          supportOnly
            ? "Cấp lại thông tin đăng nhập hoặc mở khóa trong phạm vi được ủy quyền."
            : "Quản lý tài khoản, vai trò và quyền bổ sung của nhân sự trong hộ kinh doanh."
        }
        actions={
          !supportOnly &&
          hasPermission("staff.create") && <Button onClick={() => setDialog({ kind: "add" })}>+ Thêm nhân viên</Button>
        }
      />
      <PersonnelTabs current="staff" />
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput value={search} onChange={setSearch} placeholder="Tìm theo họ tên, email, số điện thoại..." />
          <select aria-label="Vai trò nhân viên" value={roleFilter} onChange={(e) => setRoleFilter(e.target.value)}>
            <option value="">Tất cả vai trò</option>
            {(["OWNER", "MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF"] as RoleCode[]).map((role) => (
              <option value={role} key={role}>
                {ROLE_LABELS[role]}
              </option>
            ))}
          </select>
        </div>
        <Table>
          <thead>
            <tr>
              <th>Họ tên</th>
              <th>Vai trò (Role)</th>
              <th>Đăng nhập gần nhất</th>
              <th>Thiết lập</th>
              <th>Trạng thái</th>
              <th>Hành động</th>
            </tr>
          </thead>
          {loading ? (
            <LoadingRows columns={columns} />
          ) : (
            <tbody>
              {matches.map((person) => {
                const manageable = canManage(person);
                const pinRole = person.role !== "OWNER";
                return (
                  <tr key={person.userId}>
                    <td>
                      <strong>{person.fullName}</strong>
                      <p className="subtle">{person.email ?? person.phone ?? "—"}</p>
                    </td>
                    <td>{ROLE_LABELS[person.role]}</td>
                    <td>{formatDateTime(person.lastLoginAt)}</td>
                    <td>
                      <div className="row wrap">
                        {person.mustChangePassword && <Badge tone="amber">Cần đổi mật khẩu</Badge>}
                        {pinRole && person.mustSetupPin && <Badge tone="amber">Cần thiết lập PIN</Badge>}
                        {pinRole && !person.mustSetupPin && person.pinConfigured && <Badge tone="blue">Có PIN</Badge>}
                        {!person.mustChangePassword && !(pinRole && person.mustSetupPin) && !(pinRole && person.pinConfigured) && (
                          <span className="subtle">—</span>
                        )}
                      </div>
                    </td>
                    <td>
                      <StatusBadge status={USER_STATUS[person.status].status} label={USER_STATUS[person.status].label} />
                    </td>
                    <td>
                      <div className="table-actions">
                        {supportOnly ? (
                          <>
                            {hasPermission("staff.support") && person.status !== "DISABLED" && (
                              <>
                                <button
                                  disabled={!manageable}
                                  onClick={() => setDialog({ kind: "confirm", staff: person, action: "unlock" })}
                                >
                                  Mở khóa
                                </button>
                                <button
                                  disabled={!manageable}
                                  onClick={() => setDialog({ kind: "reset-password", staff: person })}
                                >
                                  Cấp lại mật khẩu
                                </button>
                                {pinRole && (
                                  <button
                                    disabled={!manageable}
                                    onClick={() => setDialog({ kind: "confirm", staff: person, action: "reset-pin" })}
                                  >
                                    Cấp lại PIN
                                  </button>
                                )}
                              </>
                            )}
                          </>
                        ) : (
                          <>
                            {hasPermission("staff.update") && (
                              <button disabled={!manageable} onClick={() => setDialog({ kind: "edit", staff: person })}>
                                Sửa
                              </button>
                            )}
                            {hasPermission("staff.permission.manage") && person.status !== "DISABLED" && (
                              <button
                                disabled={!manageable}
                                onClick={() => setDialog({ kind: "permissions", staff: person })}
                              >
                                Quyền
                              </button>
                            )}
                            {person.status === "LOCKED" && hasPermission("staff.support") && (
                              <button
                                disabled={!manageable}
                                onClick={() => setDialog({ kind: "confirm", staff: person, action: "unlock" })}
                              >
                                Mở khóa
                              </button>
                            )}
                            {person.status === "ACTIVE" && hasPermission("staff.lock") && (
                              <button
                                disabled={!manageable}
                                onClick={() => setDialog({ kind: "confirm", staff: person, action: "lock" })}
                              >
                                Khóa
                              </button>
                            )}
                            {person.status !== "DISABLED" && hasPermission("staff.lock") && (
                              <button
                                disabled={!manageable}
                                onClick={() => setDialog({ kind: "confirm", staff: person, action: "disable" })}
                              >
                                Ngừng hoạt động
                              </button>
                            )}
                          </>
                        )}
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          )}
        </Table>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        {!loading && !error && !matches.length && <EmptyState />}
        <div className="pagination">Hiển thị {matches.length} nhân viên</div>
      </section>
      <p className="subtle">
        Tài khoản có lịch sử giao dịch được ngừng hoạt động để giữ khả năng truy vết. Quản lý không được thao tác trên
        tài khoản Chủ hộ hoặc Quản lý khác.
      </p>
      {dialog?.kind === "add" && (
        <StaffForm
          roles={roles}
          onClose={() => setDialog(null)}
          onSaved={async (message) => {
            notify(message);
            setDialog(null);
            await reload();
          }}
        />
      )}
      {dialog?.kind === "edit" && (
        <StaffForm
          roles={roles}
          staff={dialog.staff}
          onClose={() => setDialog(null)}
          onSaved={async (message) => {
            notify(message);
            setDialog(null);
            await reload();
          }}
        />
      )}
      {dialog?.kind === "permissions" && (
        <PermissionsDialog
          staff={dialog.staff}
          onClose={() => setDialog(null)}
          onSaved={(message) => {
            notify(message);
            setDialog(null);
          }}
        />
      )}
      {dialog?.kind === "reset-password" && (
        <ResetPasswordDialog
          staff={dialog.staff}
          onClose={() => setDialog(null)}
          onSaved={async (message) => {
            notify(message);
            setDialog(null);
            await reload();
          }}
        />
      )}
      {dialog?.kind === "confirm" && (
        <ConfirmDialog
          title={CONFIRM_TEXT[dialog.action].title}
          message={
            <>
              <strong>{dialog.staff.fullName}</strong> · {ROLE_LABELS[dialog.staff.role]}
              <br />
              {CONFIRM_TEXT[dialog.action].message}
            </>
          }
          confirmLabel={CONFIRM_TEXT[dialog.action].confirmLabel}
          danger={CONFIRM_TEXT[dialog.action].danger}
          busy={busy}
          onCancel={() => setDialog(null)}
          onConfirm={() => runConfirm(dialog.staff, dialog.action)}
        />
      )}
    </>
  );
}

function StaffForm({
  roles,
  staff,
  onClose,
  onSaved,
}: {
  roles: RoleCode[];
  staff?: StaffView;
  onClose: () => void;
  onSaved: (message: string) => void | Promise<void>;
}) {
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const editing = Boolean(staff);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const base = {
      fullName: String(data.get("fullName") ?? "").trim(),
      email: String(data.get("email") ?? "").trim(),
      phone: String(data.get("phone") ?? "").trim(),
      role: String(data.get("role")) as RoleCode,
    };
    if (!base.email && !base.phone) {
      setError("Cần ít nhất email hoặc số điện thoại để nhân sự đăng nhập.");
      return;
    }
    setBusy(true);
    setError("");
    setFields({});
    try {
      if (staff) {
        await managementApi.updateStaff(staff.userId, base);
        await onSaved("Đã cập nhật thông tin nhân sự.");
      } else {
        const temporaryPassword = String(data.get("temporaryPassword") ?? "");
        const confirmTemporaryPassword = String(data.get("confirmTemporaryPassword") ?? "");
        if (temporaryPassword !== confirmTemporaryPassword) {
          setError("Xác nhận mật khẩu tạm không khớp.");
          return;
        }
        await managementApi.createStaff({ ...base, temporaryPassword, confirmTemporaryPassword });
        await onSaved("Đã tạo tài khoản. Nhân sự đăng nhập bằng mật khẩu tạm và phải đổi mật khẩu ngay.");
      }
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title={editing ? "Sửa thông tin nhân viên" : "Thêm nhân viên"} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <Field
          label="Họ và tên"
          name="fullName"
          defaultValue={staff?.fullName}
          placeholder="Nhập họ tên nhân viên"
          required
          error={fields.fullName}
        />
        <Field
          label="Email"
          name="email"
          type="email"
          defaultValue={staff?.email ?? ""}
          placeholder="Nhập email nhân viên"
          error={fields.email}
        />
        <Field
          label="Số điện thoại"
          name="phone"
          defaultValue={staff?.phone ?? ""}
          placeholder="Nhập số điện thoại"
          error={fields.phone}
        />
        <label className="field">
          Vai trò
          <select name="role" defaultValue={staff?.role ?? roles[roles.length - 1]}>
            {roles.map((role) => (
              <option value={role} key={role}>
                {ROLE_LABELS[role]}
              </option>
            ))}
          </select>
        </label>
        {!editing && (
          <>
            <Field
              label="Mật khẩu tạm"
              name="temporaryPassword"
              type="password"
              autoComplete="new-password"
              required
              error={fields.temporaryPassword}
            />
            <Field
              label="Xác nhận mật khẩu tạm"
              name="confirmTemporaryPassword"
              type="password"
              autoComplete="new-password"
              required
              error={fields.confirmTemporaryPassword}
            />
            <p className="form-note">
              Nhân sự đăng nhập bằng email hoặc số điện thoại và mật khẩu tạm, sau đó bắt buộc đổi mật khẩu. Quản lý,
              Thu ngân và Nhân viên kho sẽ được yêu cầu thiết lập PIN 6 chữ số.
            </p>
          </>
        )}
        {editing && <p className="form-note">Đổi vai trò sẽ thu hồi phiên đăng nhập hiện tại của nhân sự.</p>}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose} disabled={busy}>
            Hủy
          </Button>
          <Button disabled={busy}>{editing ? "Lưu" : "Thêm nhân viên"}</Button>
        </div>
      </form>
    </Modal>
  );
}

function ResetPasswordDialog({
  staff,
  onClose,
  onSaved,
}: {
  staff: StaffView;
  onClose: () => void;
  onSaved: (message: string) => void | Promise<void>;
}) {
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const temporaryPassword = String(data.get("temporaryPassword") ?? "");
    const confirmTemporaryPassword = String(data.get("confirmTemporaryPassword") ?? "");
    if (temporaryPassword !== confirmTemporaryPassword) {
      setError("Xác nhận mật khẩu tạm không khớp.");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const res = await managementApi.resetStaffPassword(staff.userId, { temporaryPassword, confirmTemporaryPassword });
      await onSaved(res.message);
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title="Cấp lại mật khẩu tạm" onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <div className="form-note">
          <strong>{staff.fullName}</strong> · {ROLE_LABELS[staff.role]}
          <p>Mọi phiên đăng nhập hiện tại bị thu hồi; nhân sự phải đổi mật khẩu sau khi đăng nhập.</p>
        </div>
        <Field
          label="Mật khẩu tạm"
          name="temporaryPassword"
          type="password"
          autoComplete="new-password"
          required
          error={fields.temporaryPassword}
        />
        <Field
          label="Xác nhận mật khẩu tạm"
          name="confirmTemporaryPassword"
          type="password"
          autoComplete="new-password"
          required
          error={fields.confirmTemporaryPassword}
        />
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose} disabled={busy}>
            Hủy
          </Button>
          <Button disabled={busy}>Cấp lại mật khẩu</Button>
        </div>
      </form>
    </Modal>
  );
}

const SERVICE_LABELS: Record<string, string> = {
  auth: "Nhân sự & tài khoản",
  sales: "Bán hàng",
  inventory: "Kho",
  product: "Sản phẩm",
  customer: "Khách hàng",
  report: "Báo cáo",
  knowledge: "Tra cứu luật",
};

function PermissionsDialog({
  staff,
  onClose,
  onSaved,
}: {
  staff: StaffView;
  onClose: () => void;
  onSaved: (message: string) => void;
}) {
  const load = useCallback(
    () => Promise.all([managementApi.permissionCatalog(), managementApi.getStaff(staff.userId)]),
    [staff.userId],
  );
  const { data, loading, error } = useLoader(load);
  const [choices, setChoices] = useState<Record<string, PermissionEffect | "">>({});
  const [saveError, setSaveError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  const catalog: PermissionCatalogEntry[] = data?.[0] ?? [];
  const detail: StaffDetail | undefined = data?.[1];
  const overrides = Object.fromEntries(detail?.overrides.map((o) => [o.permissionCode, o.effect]) ?? []);
  const current = (code: string): PermissionEffect | "" => choices[code] ?? overrides[code] ?? "";

  const services = Array.from(new Set(catalog.map((entry) => entry.serviceName)));

  async function save() {
    const list = catalog
      .map((entry) => ({ permissionCode: entry.permissionCode, effect: current(entry.permissionCode) }))
      .filter((entry): entry is { permissionCode: string; effect: PermissionEffect } => entry.effect !== "");
    setBusy(true);
    setSaveError("");
    setFields({});
    try {
      await managementApi.replacePermissions(staff.userId, list);
      onSaved("Đã cập nhật quyền. Nhân sự cần đăng nhập lại để nhận quyền mới.");
    } catch (err) {
      setSaveError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title="Quyền bổ sung" onClose={onClose} wide>
      <div className="stack">
        <div className="form-note">
          <strong>{staff.fullName}</strong> · {ROLE_LABELS[staff.role]}
          <p>
            Quyền mặc định đến từ vai trò. &quot;Cho phép&quot; cấp thêm quyền ngoài vai trò, &quot;Từ chối&quot; thu hồi
            quyền mặc định. Chỉ cấp được quyền mà bạn đang có.
          </p>
        </div>
        {loading && <Skeleton lines={4} />}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        {!loading && detail && (
          <Table maxHeight={420}>
            <thead>
              <tr>
                <th>Quyền</th>
                <th>Theo vai trò</th>
                <th>Hiệu lực</th>
              </tr>
            </thead>
            <tbody>
              {services.map((service) => (
                <PermissionGroup
                  key={service}
                  label={SERVICE_LABELS[service] ?? service}
                  entries={catalog.filter((entry) => entry.serviceName === service)}
                  detail={detail}
                  current={current}
                  fields={fields}
                  onChange={(code, effect) => setChoices((prev) => ({ ...prev, [code]: effect }))}
                />
              ))}
            </tbody>
          </Table>
        )}
        {saveError && (
          <p className="form-error" role="alert">
            {saveError}
          </p>
        )}
        <div className="form-actions">
          <Button variant="secondary" onClick={onClose} disabled={busy}>
            Hủy
          </Button>
          <Button onClick={save} disabled={busy || loading || !detail}>
            Lưu quyền
          </Button>
        </div>
      </div>
    </Modal>
  );
}

function PermissionGroup({
  label,
  entries,
  detail,
  current,
  fields,
  onChange,
}: {
  label: string;
  entries: PermissionCatalogEntry[];
  detail: StaffDetail;
  current: (code: string) => PermissionEffect | "";
  fields: Record<string, string>;
  onChange: (code: string, effect: PermissionEffect | "") => void;
}) {
  return (
    <>
      <tr>
        <th colSpan={3} scope="rowgroup">
          {label}
        </th>
      </tr>
      {entries.map((entry) => {
        const byRole = detail.rolePermissions.includes(entry.permissionCode);
        const effective = detail.effectivePermissions.includes(entry.permissionCode);
        return (
          <tr key={entry.permissionCode}>
            <td>
              <strong>{entry.description}</strong>
              <p className="subtle">{entry.permissionCode}</p>
              {fields[entry.permissionCode] && (
                <p className="field-error" role="alert">
                  {fields[entry.permissionCode]}
                </p>
              )}
            </td>
            <td>{byRole ? <Badge tone="blue">Mặc định</Badge> : effective ? <Badge>Đang có</Badge> : <span className="subtle">—</span>}</td>
            <td>
              <select
                aria-label={`Hiệu lực ${entry.permissionCode}`}
                value={current(entry.permissionCode)}
                onChange={(e) => onChange(entry.permissionCode, e.target.value as PermissionEffect | "")}
              >
                <option value="">Theo vai trò</option>
                <option value="ALLOW">Cho phép</option>
                <option value="DENY">Từ chối</option>
              </select>
            </td>
          </tr>
        );
      })}
    </>
  );
}

// ---------------------------------------------------------------------------------------------
// Tenant profile (read-only, MVP has no branches)
// ---------------------------------------------------------------------------------------------

export function StoresScreen() {
  const { user } = useSession();
  const tenant = user?.tenant;
  const status = tenant ? TENANT_STATUS[tenant.status] : undefined;
  return (
    <>
      <PageHeading
        title="Thông tin hộ kinh doanh"
        description="Thông tin đăng ký và trạng thái hoạt động của hộ kinh doanh."
      />
      <PersonnelTabs current="stores" />
      <section className="panel panel-body stack" style={{ maxWidth: 720 }}>
        {tenant ? (
          <dl className="detail-grid">
            <div>
              <dt>Tên hộ kinh doanh</dt>
              <dd>
                <strong>{tenant.businessName}</strong>
              </dd>
            </div>
            <div>
              <dt>Mã số thuế</dt>
              <dd>{tenant.taxCode}</dd>
            </div>
            <div>
              <dt>Số điện thoại</dt>
              <dd>{tenant.phone}</dd>
            </div>
            <div>
              <dt>Địa chỉ</dt>
              <dd>{tenant.address}</dd>
            </div>
            <div>
              <dt>Múi giờ · Tiền tệ</dt>
              <dd>
                {tenant.timeZone} · {tenant.currency}
              </dd>
            </div>
            <div>
              <dt>Trạng thái</dt>
              <dd>
                {status ? <StatusBadge status={status.status} label={status.label} /> : <Badge tone="gray">{tenant.status}</Badge>}
              </dd>
            </div>
          </dl>
        ) : (
          <EmptyState text="Tài khoản này không thuộc hộ kinh doanh nào." />
        )}
        <p className="subtle">
          Thay đổi thông tin đăng ký cần Admin hệ thống xác nhận. MVP chưa hỗ trợ nhiều chi nhánh.
        </p>
      </section>
    </>
  );
}

// ---------------------------------------------------------------------------------------------
// System admin
// ---------------------------------------------------------------------------------------------

type AdminTab = "tenants" | "pending" | "policies" | "audit";

type TenantDialog =
  | { kind: "confirm"; tenant: TenantAdminView; action: "approve" | "lock" | "unlock" }
  | { kind: "extend"; tenant: TenantAdminView };

const TENANT_CONFIRM = {
  approve: {
    title: "Phê duyệt đăng ký",
    message: "Cho phép Chủ hộ đăng nhập và bắt đầu sử dụng hệ thống.",
    confirmLabel: "Phê duyệt",
    danger: false,
  },
  lock: {
    title: "Khóa hộ kinh doanh",
    message: "Mọi tài khoản của hộ kinh doanh bị đăng xuất và không thể đăng nhập cho đến khi mở khóa.",
    confirmLabel: "Khóa",
    danger: true,
  },
  unlock: {
    title: "Mở khóa hộ kinh doanh",
    message: "Cho phép các tài khoản của hộ kinh doanh đăng nhập trở lại.",
    confirmLabel: "Mở khóa",
    danger: false,
  },
} as const;

export function AdminScreen() {
  const { notify } = useSession();
  const load = useCallback(() => managementApi.listTenants(), []);
  const { data: tenants, loading, error, reload } = useLoader(load);
  const [tab, setTab] = useState<AdminTab>("tenants");
  const [search, setSearch] = useState("");
  const [status, setStatus] = useState("all");
  const [dialog, setDialog] = useState<TenantDialog | null>(null);
  const [busy, setBusy] = useState(false);

  const pendingCount = (tenants ?? []).filter((item) => item.status === "PENDING").length;
  const matches = (tenants ?? []).filter(
    (item) =>
      normalizeText(`${item.taxCode} ${item.businessName} ${item.ownerName ?? ""} ${item.ownerEmail ?? ""}`).includes(
        normalizeText(search),
      ) && (tab === "pending" ? item.status === "PENDING" : status === "all" || item.status === status),
  );

  async function runTenantAction(tenant: TenantAdminView, action: "approve" | "lock" | "unlock" | "extend", months = 12) {
    setBusy(true);
    try {
      if (action === "approve") await managementApi.approveTenant(tenant.tenantId);
      else if (action === "lock") await managementApi.lockTenant(tenant.tenantId);
      else if (action === "unlock") await managementApi.unlockTenant(tenant.tenantId);
      else await managementApi.extendTenant(tenant.tenantId, months);
      notify(
        action === "approve"
          ? "Đã phê duyệt hộ kinh doanh."
          : action === "lock"
            ? "Đã khóa hộ kinh doanh và thu hồi mọi phiên đăng nhập."
            : action === "unlock"
              ? "Đã mở khóa hộ kinh doanh."
              : `Đã gia hạn dịch vụ thêm ${months} tháng.`,
      );
      setDialog(null);
      await reload();
    } catch (err) {
      notify(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHeading
        title={tab === "policies" ? "Chính sách bảo mật" : tab === "audit" ? "Nhật ký bảo mật" : "Danh sách Hộ kinh doanh"}
        description={
          tab === "policies"
            ? "Thiết lập dùng chung cho toàn hệ thống: thời hạn phiên, khóa tài khoản, mật khẩu và OTP."
            : tab === "audit"
              ? "Mọi sự kiện xác thực và quản trị trên toàn hệ thống."
              : "Quản lý thông tin và trạng thái tài khoản Hộ kinh doanh."
        }
      />
      <div className="tabs">
        <button className={tab === "tenants" ? "selected" : ""} onClick={() => setTab("tenants")}>
          Danh sách Hộ kinh doanh
        </button>
        <button className={tab === "pending" ? "selected" : ""} onClick={() => setTab("pending")}>
          Duyệt tài khoản mới <Badge tone="amber">{pendingCount}</Badge>
        </button>
        <button className={tab === "policies" ? "selected" : ""} onClick={() => setTab("policies")}>
          Chính sách bảo mật
        </button>
        <button className={tab === "audit" ? "selected" : ""} onClick={() => setTab("audit")}>
          Nhật ký bảo mật
        </button>
      </div>
      {tab === "policies" && <PoliciesPanel />}
      {tab === "audit" && <AuditPanel />}
      {(tab === "tenants" || tab === "pending") && (
        <section className="panel">
          <div className="panel-toolbar">
            <SearchInput value={search} onChange={setSearch} placeholder="Tìm theo mã số thuế, tên gian hàng, chủ hộ..." />
            {tab === "tenants" && (
              <select aria-label="Trạng thái hộ kinh doanh" value={status} onChange={(e) => setStatus(e.target.value)}>
                <option value="all">Tất cả trạng thái</option>
                {(Object.keys(TENANT_STATUS) as TenantStatus[]).map((key) => (
                  <option value={key} key={key}>
                    {TENANT_STATUS[key].label}
                  </option>
                ))}
              </select>
            )}
          </div>
          <Table>
            <thead>
              <tr>
                <th>Mã số thuế</th>
                <th>Tên gian hàng</th>
                <th>Chủ hộ</th>
                <th>Ngày tham gia</th>
                <th>Hết hạn dịch vụ</th>
                <th>Trạng thái</th>
                <th>Hành động</th>
              </tr>
            </thead>
            {loading ? (
              <LoadingRows columns={7} />
            ) : (
              <tbody>
                {matches.map((item) => (
                  <tr key={item.tenantId}>
                    <td>{item.taxCode}</td>
                    <td>
                      <strong>{item.businessName}</strong>
                      <p className="subtle">{item.address}</p>
                    </td>
                    <td>
                      {item.ownerName ?? "—"}
                      <p className="subtle">{item.ownerEmail ?? item.ownerPhone ?? ""}</p>
                    </td>
                    <td>{formatDay(item.createdAt)}</td>
                    <td>{item.serviceExpiresAt ? formatDay(item.serviceExpiresAt) : "Không giới hạn"}</td>
                    <td>
                      <StatusBadge status={TENANT_STATUS[item.status].status} label={TENANT_STATUS[item.status].label} />
                    </td>
                    <td>
                      <div className="table-actions">
                        {item.status === "PENDING" && (
                          <button onClick={() => setDialog({ kind: "confirm", tenant: item, action: "approve" })}>
                            Phê duyệt
                          </button>
                        )}
                        {item.status === "LOCKED" && (
                          <button onClick={() => setDialog({ kind: "confirm", tenant: item, action: "unlock" })}>
                            Mở khóa
                          </button>
                        )}
                        {(item.status === "ACTIVE" || item.status === "EXPIRED") && (
                          <button onClick={() => setDialog({ kind: "confirm", tenant: item, action: "lock" })}>Khóa</button>
                        )}
                        {item.status !== "PENDING" && (
                          <button onClick={() => setDialog({ kind: "extend", tenant: item })}>Gia hạn</button>
                        )}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            )}
          </Table>
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          {!loading && !error && !matches.length && (
            <EmptyState text={tab === "pending" ? "Không có yêu cầu đăng ký đang chờ." : "Không tìm thấy hộ kinh doanh."} />
          )}
          <div className="pagination">Hiển thị {matches.length} Hộ kinh doanh</div>
        </section>
      )}
      {dialog?.kind === "confirm" && (
        <ConfirmDialog
          title={TENANT_CONFIRM[dialog.action].title}
          message={
            <>
              <strong>{dialog.tenant.businessName}</strong> · MST {dialog.tenant.taxCode}
              <br />
              {TENANT_CONFIRM[dialog.action].message}
            </>
          }
          confirmLabel={TENANT_CONFIRM[dialog.action].confirmLabel}
          danger={TENANT_CONFIRM[dialog.action].danger}
          busy={busy}
          onCancel={() => setDialog(null)}
          onConfirm={() => runTenantAction(dialog.tenant, dialog.action)}
        />
      )}
      {dialog?.kind === "extend" && (
        <Modal title="Gia hạn dịch vụ" onClose={() => setDialog(null)}>
          <form
            className="stack"
            onSubmit={(event) => {
              event.preventDefault();
              const months = Number(new FormData(event.currentTarget).get("months"));
              void runTenantAction(dialog.tenant, "extend", months);
            }}
          >
            <div className="form-note">
              <strong>{dialog.tenant.businessName}</strong>
              <p>
                Hạn hiện tại:{" "}
                {dialog.tenant.serviceExpiresAt ? formatDay(dialog.tenant.serviceExpiresAt) : "không giới hạn"}. Gia hạn
                tính từ hạn hiện tại nếu còn hiệu lực, ngược lại tính từ hôm nay.
              </p>
            </div>
            <Field label="Số tháng gia hạn" name="months" type="number" min={1} max={60} defaultValue={12} required />
            <div className="form-actions">
              <Button type="button" variant="secondary" onClick={() => setDialog(null)} disabled={busy}>
                Hủy
              </Button>
              <Button disabled={busy}>Gia hạn</Button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}

const POLICY_LABELS: Record<string, string> = {
  "auth.access_token_ttl_minutes": "Thời hạn access token (phút)",
  "auth.refresh_token_ttl_days": "Thời hạn phiên đăng nhập (ngày)",
  "auth.max_failed_attempts": "Số lần nhập sai tối đa trước khi khóa",
  "auth.otp_ttl_minutes": "Thời hạn mã OTP (phút)",
  "auth.otp_max_attempts": "Số lần thử OTP tối đa",
  "auth.password_min_length": "Độ dài mật khẩu tối thiểu",
  "auth.password_require_uppercase": "Mật khẩu cần chữ in hoa",
  "auth.password_require_digit": "Mật khẩu cần chữ số",
  "auth.password_require_special": "Mật khẩu cần ký tự đặc biệt",
  "auth.password_history_size": "Số mật khẩu cũ không được dùng lại",
};

function PoliciesPanel() {
  const { notify } = useSession();
  const load = useCallback(() => managementApi.listPolicies(), []);
  const { data: policies, loading, error, reload } = useLoader(load);
  const [draft, setDraft] = useState<Record<string, number | boolean>>({});
  const [saveError, setSaveError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  const valueOf = (policy: PolicyView) => draft[policy.key] ?? policy.value;
  const dirty = (policies ?? []).some((policy) => policy.key in draft && draft[policy.key] !== policy.value);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const changes = Object.fromEntries(
      (policies ?? []).filter((policy) => policy.key in draft && draft[policy.key] !== policy.value).map((policy) => [policy.key, draft[policy.key]]),
    );
    if (!Object.keys(changes).length) return;
    setBusy(true);
    setSaveError("");
    setFields({});
    try {
      await managementApi.updatePolicies(changes);
      setDraft({});
      notify("Đã lưu chính sách bảo mật. Áp dụng cho các lần đăng nhập và đổi mật khẩu tiếp theo.");
      await reload();
    } catch (err) {
      setSaveError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="panel panel-body">
      {loading && <Skeleton lines={5} />}
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      {policies && (
        <form className="stack" onSubmit={save} style={{ maxWidth: 720 }}>
          {policies.map((policy) => (
            <div className="field" key={policy.key}>
              <label htmlFor={`policy-${policy.key}`}>{POLICY_LABELS[policy.key] ?? policy.key}</label>
              {typeof policy.defaultValue === "boolean" ? (
                <select
                  id={`policy-${policy.key}`}
                  value={String(valueOf(policy))}
                  onChange={(e) => setDraft((prev) => ({ ...prev, [policy.key]: e.target.value === "true" }))}
                >
                  <option value="true">Bắt buộc</option>
                  <option value="false">Không bắt buộc</option>
                </select>
              ) : (
                <input
                  id={`policy-${policy.key}`}
                  type="number"
                  value={String(valueOf(policy))}
                  onChange={(e) => setDraft((prev) => ({ ...prev, [policy.key]: Number(e.target.value) }))}
                />
              )}
              <span className="subtle">
                Mặc định: {typeof policy.defaultValue === "boolean" ? (policy.defaultValue ? "bắt buộc" : "không bắt buộc") : policy.defaultValue}
                {policy.updatedAt ? ` · Cập nhật ${formatDateTime(policy.updatedAt)}` : ""}
              </span>
              {fields[policy.key] && (
                <span className="field-error" role="alert">
                  {fields[policy.key]}
                </span>
              )}
            </div>
          ))}
          {saveError && (
            <p className="form-error" role="alert">
              {saveError}
            </p>
          )}
          <div className="form-actions">
            <Button type="button" variant="secondary" onClick={() => setDraft({})} disabled={!dirty || busy}>
              Hoàn tác
            </Button>
            <Button disabled={!dirty || busy}>Lưu chính sách</Button>
          </div>
        </form>
      )}
    </section>
  );
}

// ---------------------------------------------------------------------------------------------
// Audit
// ---------------------------------------------------------------------------------------------

const ACTION_LABELS: Record<string, string> = {
  LOGIN_PASSWORD: "Đăng nhập mật khẩu",
  LOGIN_PIN: "Đăng nhập PIN",
  LOGOUT: "Đăng xuất",
  TOKEN_REFRESH: "Làm mới phiên",
  REFRESH_TOKEN_REUSE: "Tái sử dụng refresh token",
  OWNER_REGISTER: "Đăng ký chủ hộ",
  PASSWORD_CHANGE: "Đổi mật khẩu",
  PASSWORD_RECOVERY_REQUEST: "Yêu cầu khôi phục mật khẩu",
  PASSWORD_RECOVERY_RESET: "Đặt lại mật khẩu qua OTP",
  PIN_SETUP: "Thiết lập PIN",
  STAFF_CREATE: "Tạo nhân sự",
  STAFF_UPDATE: "Sửa nhân sự",
  STAFF_LOCK: "Khóa nhân sự",
  STAFF_UNLOCK: "Mở khóa nhân sự",
  STAFF_DISABLE: "Ngừng hoạt động nhân sự",
  STAFF_RESET_PASSWORD: "Cấp lại mật khẩu",
  STAFF_RESET_PIN: "Cấp lại PIN",
  STAFF_PERMISSION_UPDATE: "Cập nhật quyền nhân sự",
  TENANT_APPROVE: "Phê duyệt hộ kinh doanh",
  TENANT_LOCK: "Khóa hộ kinh doanh",
  TENANT_UNLOCK: "Mở khóa hộ kinh doanh",
  TENANT_EXTEND: "Gia hạn dịch vụ",
  POLICY_UPDATE: "Cập nhật chính sách",
};

const PAGE_SIZE = 25;

export function AuditPanel() {
  const [page, setPage] = useState(0);
  const [action, setAction] = useState("");
  const [result, setResult] = useState("");
  const load = useCallback(
    () => managementApi.audit({ page, size: PAGE_SIZE, action: action || undefined, result: result || undefined }),
    [page, action, result],
  );
  const { data, loading, error } = useLoader(load);
  const totalPages = data ? Math.max(1, Math.ceil(data.totalElements / PAGE_SIZE)) : 1;

  return (
    <section className="panel">
      <div className="panel-toolbar">
        <select
          aria-label="Loại sự kiện"
          value={action}
          onChange={(e) => {
            setAction(e.target.value);
            setPage(0);
          }}
        >
          <option value="">Mọi sự kiện</option>
          {Object.entries(ACTION_LABELS).map(([code, label]) => (
            <option value={code} key={code}>
              {label}
            </option>
          ))}
        </select>
        <select
          aria-label="Kết quả"
          value={result}
          onChange={(e) => {
            setResult(e.target.value);
            setPage(0);
          }}
        >
          <option value="">Mọi kết quả</option>
          <option value="SUCCEEDED">Thành công</option>
          <option value="FAILED">Thất bại</option>
        </select>
      </div>
      <Table zebra>
        <thead>
          <tr>
            <th>Thời gian</th>
            <th>Sự kiện</th>
            <th>Người thực hiện</th>
            <th>Đối tượng</th>
            <th>Kết quả</th>
            <th>Chi tiết</th>
          </tr>
        </thead>
        {loading ? (
          <LoadingRows columns={6} />
        ) : (
          <tbody>
            {(data?.items ?? []).map((entry: AuditEntry) => (
              <tr key={entry.auditId}>
                <td>{formatDateTime(entry.occurredAt)}</td>
                <td>
                  <strong>{ACTION_LABELS[entry.action] ?? entry.action}</strong>
                  {data?.systemScope && entry.tenantId && <p className="subtle">{entry.tenantId.slice(0, 8)}…</p>}
                </td>
                <td>{entry.actorName ?? (entry.actorUserId ? entry.actorUserId.slice(0, 8) + "…" : "Hệ thống")}</td>
                <td>{entry.targetName ?? (entry.targetUserId ? entry.targetUserId.slice(0, 8) + "…" : "—")}</td>
                <td>
                  <Badge tone={entry.result === "SUCCEEDED" ? "green" : "red"}>
                    {entry.result === "SUCCEEDED" ? "Thành công" : "Thất bại"}
                  </Badge>
                </td>
                <td>
                  <span className="subtle">{entry.details ? summarizeDetails(entry.details) : "—"}</span>
                </td>
              </tr>
            ))}
          </tbody>
        )}
      </Table>
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      {!loading && !error && !data?.items.length && <EmptyState text="Chưa có sự kiện nào." />}
      <div className="pagination">
        <span>
          Trang {page + 1}/{totalPages} · {data?.totalElements ?? 0} sự kiện
        </span>
        <Button variant="ghost" onClick={() => setPage((p) => Math.max(0, p - 1))} disabled={page === 0 || loading}>
          ‹ Trước
        </Button>
        <Button variant="ghost" onClick={() => setPage((p) => p + 1)} disabled={page + 1 >= totalPages || loading}>
          Sau ›
        </Button>
      </div>
    </section>
  );
}

function summarizeDetails(details: Record<string, unknown>) {
  const text = Object.entries(details)
    .map(([key, value]) => `${key}: ${Array.isArray(value) ? value.join(", ") : String(value)}`)
    .join(" · ");
  return text.length > 140 ? `${text.slice(0, 140)}…` : text;
}

export function AuditScreen() {
  return (
    <>
      <PageHeading
        title="Nhật ký bảo mật"
        description="Lịch sử đăng nhập, thay đổi tài khoản và quyền trong hộ kinh doanh."
      />
      <PersonnelTabs current="audit" />
      <AuditPanel />
    </>
  );
}

// ---------------------------------------------------------------------------------------------
// Account
// ---------------------------------------------------------------------------------------------

export function AccountScreen() {
  const { user, hasPermission } = useSession();
  if (!user) return null;
  const canUsePin = user.role === "MANAGER" || user.role === "SALES_STAFF" || user.role === "WAREHOUSE_STAFF";
  return (
    <>
      <PageHeading title="Hồ sơ tài khoản" description="Thông tin tài khoản và thiết lập đăng nhập." />
      <section className="panel panel-body stack" style={{ maxWidth: 700 }}>
        <dl className="detail-grid">
          <div>
            <dt>Họ và tên</dt>
            <dd>{user.fullName}</dd>
          </div>
          <div>
            <dt>Vai trò</dt>
            <dd>{ROLE_LABELS[user.role]}</dd>
          </div>
          <div>
            <dt>Email</dt>
            <dd>{user.email ?? "—"}</dd>
          </div>
          <div>
            <dt>Số điện thoại</dt>
            <dd>{user.phone ?? "—"}</dd>
          </div>
          <div>
            <dt>Hộ kinh doanh</dt>
            <dd>{user.tenant?.businessName ?? "Toàn hệ thống"}</dd>
          </div>
          <div>
            <dt>Thiết lập bắt buộc</dt>
            <dd>
              {user.mustChangePassword ? (
                <Badge tone="amber">Cần đổi mật khẩu</Badge>
              ) : user.mustSetupPin ? (
                <Badge tone="amber">Cần thiết lập PIN</Badge>
              ) : (
                <Badge>Hoàn tất</Badge>
              )}
            </dd>
          </div>
          <div>
            <dt>Quyền hiệu lực</dt>
            <dd>
              <span className="subtle">{user.permissions.length} quyền</span>
              <p className="subtle" style={{ fontWeight: 400 }}>
                {user.permissions.join(", ")}
              </p>
            </dd>
          </div>
        </dl>
        <div className="row wrap">
          <Link className="button button-primary" href="/account/change-password">
            Đổi mật khẩu
          </Link>
          {canUsePin && (
            <Link className="button button-secondary" href="/setup-pin">
              Thiết lập PIN
            </Link>
          )}
          {hasPermission("staff.support") && (
            <Link className="button button-secondary" href="/staff/support">
              Hỗ trợ tài khoản nhân viên
            </Link>
          )}
        </div>
      </section>
    </>
  );
}
