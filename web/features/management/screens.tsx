"use client";
import Link from "next/link";
import { useCallback, useEffect, useMemo, useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Modal,
  PageHeading,
  SearchInput,
  type BadgeTone,
} from "@/components/ui";
import { managementApi } from "@/features/management/api";
import { useSession } from "@/features/session/provider";
import { errorMessage, fieldErrors } from "@/lib/api";
import { formatDate } from "@/lib/format";
import {
  manageableRoles,
  PERMISSION_CATALOG,
  ROLE_LABELS,
  SECURITY_POLICY_META,
  type AuditLogEntry,
  type AuditLogPage,
  type AuditResult,
  type PermissionCatalogEntry,
  type PermissionEffect,
  type PermissionOverride,
  type RoleCode,
  type SecurityPoliciesResponse,
  type SecurityPolicyKey,
  type StaffMember,
  type StaffPermissionsResponse,
  type TenantStatus,
  type TenantSummary,
  type UserStatus,
} from "@/types/auth";

const USER_STATUS_META: Record<UserStatus, { label: string; tone: BadgeTone }> = {
  ACTIVE: { label: "Hoạt động", tone: "green" },
  LOCKED: { label: "Bị khóa", tone: "red" },
  DISABLED: { label: "Ngừng hoạt động", tone: "gray" },
};

const TENANT_STATUS_META: Record<TenantStatus, { label: string; tone: BadgeTone }> = {
  PENDING: { label: "Chờ phê duyệt", tone: "amber" },
  ACTIVE: { label: "Hoạt động", tone: "green" },
  LOCKED: { label: "Bị khóa", tone: "red" },
  EXPIRED: { label: "Hết hạn", tone: "gray" },
};

const SERVICE_LABELS: Record<string, string> = {
  auth: "Xác thực & Nhân sự",
  sales: "Bán hàng & Hóa đơn",
  product: "Sản phẩm & Danh mục",
  customer: "Khách hàng",
  inventory: "Kho hàng",
  report: "Báo cáo",
  knowledge: "Trợ lý & tài liệu",
  other: "Quyền khác",
};

type SupportAction = "unlock" | "reset-password" | "reset-pin" | "lock" | "disable";
type OverrideChoice = "DEFAULT" | PermissionEffect;

function formatDateTime(value: string | null): string {
  if (!value) return "—";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return formatDate(value);
  return new Intl.DateTimeFormat("vi-VN", {
    dateStyle: "short",
    timeStyle: "short",
  }).format(date);
}

function toLocalDateTimeInput(iso: string | null): string {
  if (!iso) return "";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function toIsoFromLocalInput(localValue: string): string | null {
  const trimmed = localValue.trim();
  if (!trimmed) return null;
  const date = new Date(trimmed);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

function PersonnelTabs({ active }: { active: "staff" | "support" | "audit" }) {
  const { hasPermission } = useSession();
  return (
    <div className="tabs">
      <Link className={active === "staff" ? "selected" : ""} href="/staff">
        Danh sách nhân sự
      </Link>
      <Link className={active === "support" ? "selected" : ""} href="/staff/support">
        Hỗ trợ tài khoản
      </Link>
      {hasPermission("audit.view.tenant") && (
        <Link className={active === "audit" ? "selected" : ""} href="/staff/audit">
          Nhật ký bảo mật
        </Link>
      )}
    </div>
  );
}

export function StaffScreen({ supportOnly = false }: { supportOnly?: boolean }) {
  const { user, hasPermission, notify } = useSession();

  const [staff, setStaff] = useState<StaffMember[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState("");
  const [reloadTick, setReloadTick] = useState(0);

  const [search, setSearch] = useState("");
  const [roleFilter, setRoleFilter] = useState<RoleCode | "">("");
  const [statusFilter, setStatusFilter] = useState<UserStatus | "">("");

  // Add staff modal
  const [adding, setAdding] = useState(false);
  const [addBusy, setAddBusy] = useState(false);
  const [addError, setAddError] = useState("");
  const [addFields, setAddFields] = useState<Record<string, string>>({});

  // Edit staff modal
  const [editingPerson, setEditingPerson] = useState<StaffMember | null>(null);
  const [editBusy, setEditBusy] = useState(false);
  const [editError, setEditError] = useState("");
  const [editFields, setEditFields] = useState<Record<string, string>>({});

  // Permissions modal
  const [permPerson, setPermPerson] = useState<StaffMember | null>(null);
  const [permData, setPermData] = useState<StaffPermissionsResponse | null>(null);
  const [permLoading, setPermLoading] = useState(false);
  const [permBusy, setPermBusy] = useState(false);
  const [permError, setPermError] = useState("");
  const [overrideDraft, setOverrideDraft] = useState<Record<string, OverrideChoice>>({});

  // Support / Lock modal
  const [supportPerson, setSupportPerson] = useState<StaffMember | null>(null);
  const [supportAction, setSupportAction] = useState<SupportAction>("reset-password");
  const [supportBusy, setSupportBusy] = useState(false);
  const [supportError, setSupportError] = useState("");
  const [supportFields, setSupportFields] = useState<Record<string, string>>({});
  const [tempPassword, setTempPassword] = useState("");
  const [confirmTempPassword, setConfirmTempPassword] = useState("");

  useEffect(() => {
    let cancelled = false;
    managementApi
      .listStaff({
        roleCode: roleFilter || undefined,
        status: statusFilter || undefined,
        search: search || undefined,
      })
      .then((items) => {
        if (!cancelled) {
          setStaff(items);
          setLoadError("");
        }
      })
      .catch((err) => {
        if (!cancelled) {
          setLoadError(errorMessage(err));
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [roleFilter, statusFilter, search, reloadTick]);

  const triggerReload = useCallback(() => {
    setLoading(true);
    setReloadTick((n) => n + 1);
  }, []);

  const allowedManagedRoles = useMemo(
    () => (user ? manageableRoles(user.role) : []),
    [user],
  );

  const canManage = useCallback(
    (person: StaffMember) =>
      Boolean(user) &&
      person.userId !== user?.userId &&
      allowedManagedRoles.includes(person.roleCode),
    [user, allowedManagedRoles],
  );

  const availableSupportActions = useCallback(
    (person: StaffMember): { value: SupportAction; label: string }[] => {
      const options: { value: SupportAction; label: string }[] = [];
      if (hasPermission("staff.support")) {
        if (person.status === "LOCKED" || person.pinLocked) {
          options.push({ value: "unlock", label: "Mở khóa tài khoản / PIN" });
        }
        if (person.status !== "DISABLED") {
          options.push({ value: "reset-password", label: "Đặt lại mật khẩu tạm" });
          options.push({ value: "reset-pin", label: "Đặt lại mã PIN" });
        }
      }
      if (hasPermission("staff.lock")) {
        if (person.status === "ACTIVE") {
          options.push({ value: "lock", label: "Khóa tài khoản" });
        }
        if (person.status !== "DISABLED") {
          options.push({ value: "disable", label: "Ngừng hoạt động vĩnh viễn" });
        }
      }
      return options;
    },
    [hasPermission],
  );

  function openSupportModal(person: StaffMember) {
    const options = availableSupportActions(person);
    setSupportPerson(person);
    setSupportAction(options[0]?.value ?? "reset-password");
    setSupportError("");
    setSupportFields({});
    setTempPassword("");
    setConfirmTempPassword("");
  }

  async function openPermissionsModal(person: StaffMember) {
    setPermPerson(person);
    setPermData(null);
    setPermError("");
    setPermLoading(true);
    try {
      const detail = await managementApi.getStaffPermissions(person.userId);
      setPermData(detail);
      const draft: Record<string, OverrideChoice> = {};
      for (const item of detail.overrides) {
        draft[item.permissionCode] = item.effect;
      }
      setOverrideDraft(draft);
    } catch (err) {
      setPermError(errorMessage(err));
    } finally {
      setPermLoading(false);
    }
  }

  async function handleCreateStaff(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const fullName = String(data.get("fullName") ?? "").trim();
    const email = String(data.get("email") ?? "").trim();
    const phone = String(data.get("phone") ?? "").trim();
    const roleCode = String(data.get("roleCode") ?? "") as RoleCode;
    const temporaryPassword = String(data.get("temporaryPassword") ?? "");

    setAddBusy(true);
    setAddError("");
    setAddFields({});
    try {
      await managementApi.createStaff({
        fullName,
        email: email || null,
        phone: phone || null,
        roleCode,
        temporaryPassword,
      });
      setAdding(false);
      notify(`Đã tạo tài khoản cho ${fullName}.`);
      triggerReload();
    } catch (err) {
      setAddError(errorMessage(err));
      setAddFields(fieldErrors(err));
    } finally {
      setAddBusy(false);
    }
  }

  async function handleEditStaff(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!editingPerson) return;
    const data = new FormData(event.currentTarget);
    const fullName = String(data.get("fullName") ?? "").trim();
    const email = String(data.get("email") ?? "").trim();
    const phone = String(data.get("phone") ?? "").trim();
    const roleCode = String(data.get("roleCode") ?? "") as RoleCode;

    setEditBusy(true);
    setEditError("");
    setEditFields({});
    try {
      await managementApi.updateStaff(editingPerson.userId, {
        fullName,
        email: email || null,
        phone: phone || null,
        roleCode,
      });
      setEditingPerson(null);
      notify(`Đã cập nhật thông tin ${fullName}.`);
      triggerReload();
    } catch (err) {
      setEditError(errorMessage(err));
      setEditFields(fieldErrors(err));
    } finally {
      setEditBusy(false);
    }
  }

  async function handleSavePermissions() {
    if (!permPerson) return;
    const overrides: PermissionOverride[] = Object.entries(overrideDraft)
      .filter(([, choice]) => choice === "ALLOW" || choice === "DENY")
      .map(([permissionCode, effect]) => ({
        permissionCode,
        effect: effect as PermissionEffect,
      }));

    setPermBusy(true);
    setPermError("");
    try {
      const updated = await managementApi.replaceStaffPermissions(permPerson.userId, overrides);
      setPermData(updated);
      const nextDraft: Record<string, OverrideChoice> = {};
      for (const item of updated.overrides) {
        nextDraft[item.permissionCode] = item.effect;
      }
      setOverrideDraft(nextDraft);
      notify(`Đã cập nhật phân quyền cho ${permPerson.fullName}.`);
      setPermPerson(null);
    } catch (err) {
      setPermError(errorMessage(err));
    } finally {
      setPermBusy(false);
    }
  }

  async function handleSupportSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!supportPerson) return;
    setSupportBusy(true);
    setSupportError("");
    setSupportFields({});
    try {
      if (supportAction === "unlock") {
        const res = await managementApi.unlockStaff(supportPerson.userId);
        notify(res.message);
      } else if (supportAction === "reset-password") {
        const res = await managementApi.resetStaffPassword(
          supportPerson.userId,
          tempPassword,
          confirmTempPassword,
        );
        notify(res.message);
      } else if (supportAction === "reset-pin") {
        const res = await managementApi.resetStaffPin(supportPerson.userId);
        notify(res.message);
      } else if (supportAction === "lock") {
        await managementApi.lockStaff(supportPerson.userId);
        notify(`Đã khóa tài khoản ${supportPerson.fullName} và thu hồi toàn bộ phiên.`);
      } else if (supportAction === "disable") {
        await managementApi.disableStaff(supportPerson.userId);
        notify(`Đã ngừng hoạt động tài khoản ${supportPerson.fullName}.`);
      }
      setSupportPerson(null);
      triggerReload();
    } catch (err) {
      setSupportError(errorMessage(err));
      setSupportFields(fieldErrors(err));
    } finally {
      setSupportBusy(false);
    }
  }

  const catalogGroups = useMemo(() => {
    const map = new Map<string, PermissionCatalogEntry>();
    for (const entry of PERMISSION_CATALOG) {
      map.set(entry.permissionCode, entry);
    }
    if (permData) {
      const extraCodes = [
        ...permData.rolePermissions,
        ...permData.effectivePermissions,
        ...permData.overrides.map((o) => o.permissionCode),
      ];
      for (const code of extraCodes) {
        if (!map.has(code)) {
          map.set(code, {
            permissionCode: code,
            serviceName: code.split(".")[0] || "other",
            description: code,
          });
        }
      }
    }
    const grouped = new Map<string, PermissionCatalogEntry[]>();
    for (const entry of map.values()) {
      const list = grouped.get(entry.serviceName) ?? [];
      list.push(entry);
      grouped.set(entry.serviceName, list);
    }
    return Array.from(grouped.entries());
  }, [permData]);

  const previewEffective = useMemo(() => {
    if (!permData) return [];
    const set = new Set(permData.rolePermissions);
    for (const [code, choice] of Object.entries(overrideDraft)) {
      if (choice === "ALLOW") set.add(code);
      if (choice === "DENY") set.delete(code);
    }
    return Array.from(set).sort();
  }, [permData, overrideDraft]);

  return (
    <>
      <PageHeading
        title={supportOnly ? "Hỗ trợ tài khoản nhân viên" : "Nhân sự"}
        description={
          supportOnly
            ? "Mở khóa tài khoản, cấp lại mật khẩu tạm hoặc đặt lại mã PIN trong phạm vi được ủy quyền."
            : "Quản lý danh sách nhân viên, vai trò và phân quyền ngoại lệ."
        }
        actions={
          !supportOnly &&
          hasPermission("staff.create") &&
          allowedManagedRoles.length > 0 && (
            <Button
              onClick={() => {
                setAdding(true);
                setAddError("");
                setAddFields({});
              }}
            >
              + Thêm nhân viên
            </Button>
          )
        }
      />
      <PersonnelTabs active={supportOnly ? "support" : "staff"} />
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={(value) => {
              setLoading(true);
              setSearch(value);
            }}
            placeholder="Tìm theo họ tên, email, số điện thoại..."
          />
          <select
            aria-label="Lọc theo vai trò"
            value={roleFilter}
            onChange={(e) => {
              setLoading(true);
              setRoleFilter(e.target.value as RoleCode | "");
            }}
          >
            <option value="">Tất cả vai trò</option>
            <option value="OWNER">{ROLE_LABELS.OWNER}</option>
            <option value="MANAGER">{ROLE_LABELS.MANAGER}</option>
            <option value="SALES_STAFF">{ROLE_LABELS.SALES_STAFF}</option>
            <option value="WAREHOUSE_STAFF">{ROLE_LABELS.WAREHOUSE_STAFF}</option>
          </select>
          <select
            aria-label="Lọc theo trạng thái"
            value={statusFilter}
            onChange={(e) => {
              setLoading(true);
              setStatusFilter(e.target.value as UserStatus | "");
            }}
          >
            <option value="">Tất cả trạng thái</option>
            <option value="ACTIVE">Hoạt động</option>
            <option value="LOCKED">Bị khóa</option>
            <option value="DISABLED">Ngừng hoạt động</option>
          </select>
          <Button variant="secondary" type="button" onClick={triggerReload} disabled={loading}>
            Tải lại
          </Button>
        </div>

        {loadError && (
          <div className="panel-body">
            <p className="form-error" role="alert">
              {loadError}
            </p>
          </div>
        )}

        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Nhân viên</th>
                <th>Vai trò</th>
                <th>Trạng thái &amp; Bảo mật</th>
                <th>Đăng nhập gần nhất</th>
                <th>Hành động</th>
              </tr>
            </thead>
            <tbody>
              {staff.map((person) => {
                const statusMeta = USER_STATUS_META[person.status];
                const manageable = canManage(person);
                const actions = availableSupportActions(person);
                return (
                  <tr key={person.userId}>
                    <td>
                      <strong>{person.fullName}</strong>
                      <p className="subtle">
                        {[person.email, person.phone].filter(Boolean).join(" · ") || "Chưa có email/SĐT"}
                      </p>
                    </td>
                    <td>{ROLE_LABELS[person.roleCode]}</td>
                    <td>
                      <div className="row wrap">
                        <Badge tone={statusMeta.tone}>{statusMeta.label}</Badge>
                        {person.mustChangePassword && <Badge tone="amber">Cần đổi MK</Badge>}
                        {person.mustSetupPin && <Badge tone="gray">Chưa tạo PIN</Badge>}
                        {person.pinLocked && <Badge tone="red">Khóa PIN</Badge>}
                      </div>
                    </td>
                    <td>{formatDateTime(person.lastLoginAt)}</td>
                    <td>
                      <div className="table-actions">
                        {!supportOnly && hasPermission("staff.update") && (
                          <button
                            type="button"
                            disabled={!manageable}
                            onClick={() => {
                              setEditingPerson(person);
                              setEditError("");
                              setEditFields({});
                            }}
                          >
                            Sửa
                          </button>
                        )}
                        {!supportOnly && hasPermission("staff.permission.manage") && (
                          <button
                            type="button"
                            disabled={!manageable}
                            onClick={() => void openPermissionsModal(person)}
                          >
                            Phân quyền
                          </button>
                        )}
                        {actions.length > 0 && (
                          <button
                            type="button"
                            disabled={!manageable}
                            onClick={() => openSupportModal(person)}
                          >
                            {supportOnly ? "Hỗ trợ tài khoản" : "Hỗ trợ"}
                          </button>
                        )}
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>

        {!loading && !staff.length && (
          <EmptyState text="Không có nhân sự phù hợp với bộ lọc hiện tại." />
        )}
        <div className="pagination">
          {loading ? "Đang tải danh sách nhân sự…" : `Hiển thị ${staff.length} nhân sự`}
        </div>
      </section>
      <p className="subtle">
        Chủ hộ quản lý được Quản lý, Thu ngân và Nhân viên kho. Quản lý chỉ quản lý được Thu ngân và Nhân viên kho.
      </p>

      {adding && (
        <Modal title="Thêm nhân viên" onClose={() => setAdding(false)}>
          <form className="stack" onSubmit={handleCreateStaff}>
            <Field
              label="Họ và tên"
              name="fullName"
              placeholder="Nhập họ tên nhân viên"
              error={addFields.fullName}
              required
            />
            <Field
              label="Email (tùy chọn nếu có SĐT)"
              name="email"
              type="email"
              placeholder="nhanvien@cuahang.vn"
              error={addFields.email}
            />
            <Field
              label="Số điện thoại (tùy chọn nếu có email)"
              name="phone"
              placeholder="0901234567"
              error={addFields.phone}
            />
            <label className="field">
              Vai trò
              <select name="roleCode" defaultValue={allowedManagedRoles[0] ?? "SALES_STAFF"}>
                {allowedManagedRoles.map((roleCode) => (
                  <option value={roleCode} key={roleCode}>
                    {ROLE_LABELS[roleCode]}
                  </option>
                ))}
              </select>
              {addFields.roleCode && <span className="field-error">{addFields.roleCode}</span>}
            </label>
            <Field
              label="Mật khẩu tạm ban đầu"
              name="temporaryPassword"
              type="password"
              placeholder="Nhập mật khẩu tạm cho lần đăng nhập đầu"
              error={addFields.temporaryPassword}
              required
            />
            {addError && (
              <p className="form-error" role="alert">
                {addError}
              </p>
            )}
            <div className="form-actions">
              <Button type="button" variant="secondary" onClick={() => setAdding(false)} disabled={addBusy}>
                Hủy
              </Button>
              <Button disabled={addBusy}>{addBusy ? "Đang tạo…" : "Thêm nhân viên"}</Button>
            </div>
          </form>
        </Modal>
      )}

      {editingPerson && (
        <Modal title="Chỉnh sửa thông tin nhân sự" onClose={() => setEditingPerson(null)}>
          <form className="stack" onSubmit={handleEditStaff}>
            <Field
              label="Họ và tên"
              name="fullName"
              defaultValue={editingPerson.fullName}
              error={editFields.fullName}
              required
            />
            <Field
              label="Email"
              name="email"
              type="email"
              defaultValue={editingPerson.email ?? ""}
              error={editFields.email}
            />
            <Field
              label="Số điện thoại"
              name="phone"
              defaultValue={editingPerson.phone ?? ""}
              error={editFields.phone}
            />
            <label className="field">
              Vai trò
              <select name="roleCode" defaultValue={editingPerson.roleCode}>
                {allowedManagedRoles.map((roleCode) => (
                  <option value={roleCode} key={roleCode}>
                    {ROLE_LABELS[roleCode]}
                  </option>
                ))}
              </select>
              {editFields.roleCode && <span className="field-error">{editFields.roleCode}</span>}
            </label>
            {editError && (
              <p className="form-error" role="alert">
                {editError}
              </p>
            )}
            <div className="form-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setEditingPerson(null)}
                disabled={editBusy}
              >
                Hủy
              </Button>
              <Button disabled={editBusy}>{editBusy ? "Đang lưu…" : "Lưu thay đổi"}</Button>
            </div>
          </form>
        </Modal>
      )}

      {permPerson && (
        <Modal
          wide
          title={`Phân quyền ngoại lệ · ${permPerson.fullName}`}
          onClose={() => setPermPerson(null)}
        >
          <div className="stack">
            <div className="form-note">
              <strong>
                Vai trò gốc: {ROLE_LABELS[permData?.roleCode ?? permPerson.roleCode]}
              </strong>
              <p>
                Chọn ALLOW để cấp thêm quyền ngoài vai trò gốc, DENY để thu hồi quyền mặc định, hoặc để Mặc định theo vai trò.
              </p>
            </div>

            {permLoading && <p className="muted">Đang tải danh sách quyền…</p>}
            {permError && (
              <p className="form-error" role="alert">
                {permError}
              </p>
            )}

            {permData && !permLoading && (
              <>
                <div style={{ maxHeight: 380, overflowY: "auto", paddingRight: 4 }}>
                  <div className="stack">
                    {catalogGroups.map(([serviceName, entries]) => (
                      <div key={serviceName} className="panel panel-body stack">
                        <strong>{SERVICE_LABELS[serviceName] ?? serviceName}</strong>
                        <div className="table-scroll">
                          <table>
                            <thead>
                              <tr>
                                <th>Mã quyền</th>
                                <th>Mặc định vai trò</th>
                                <th>Ngoại lệ</th>
                              </tr>
                            </thead>
                            <tbody>
                              {entries.map((entry) => {
                                const byRole = permData.rolePermissions.includes(entry.permissionCode);
                                const choice = overrideDraft[entry.permissionCode] ?? "DEFAULT";
                                return (
                                  <tr key={entry.permissionCode}>
                                    <td>
                                      <strong>{entry.permissionCode}</strong>
                                      <p className="subtle">{entry.description}</p>
                                    </td>
                                    <td>
                                      <Badge tone={byRole ? "green" : "gray"}>
                                        {byRole ? "Có theo vai trò" : "Không có"}
                                      </Badge>
                                    </td>
                                    <td>
                                      <select
                                        aria-label={`Ngoại lệ cho ${entry.permissionCode}`}
                                        value={choice}
                                        onChange={(e) => {
                                          const next = e.target.value as OverrideChoice;
                                          setOverrideDraft((prev) => ({
                                            ...prev,
                                            [entry.permissionCode]: next,
                                          }));
                                        }}
                                      >
                                        <option value="DEFAULT">Mặc định theo vai trò</option>
                                        <option value="ALLOW">ALLOW (Cho phép)</option>
                                        <option value="DENY">DENY (Từ chối)</option>
                                      </select>
                                    </td>
                                  </tr>
                                );
                              })}
                            </tbody>
                          </table>
                        </div>
                      </div>
                    ))}
                  </div>
                </div>

                <div className="form-note">
                  <strong>Quyền hiệu lực sau khi lưu ({previewEffective.length}):</strong>
                  <div className="row wrap" style={{ marginTop: 6 }}>
                    {previewEffective.map((code) => (
                      <Badge key={code} tone="blue">
                        {code}
                      </Badge>
                    ))}
                  </div>
                </div>

                <div className="form-actions">
                  <Button
                    type="button"
                    variant="secondary"
                    onClick={() => setPermPerson(null)}
                    disabled={permBusy}
                  >
                    Đóng
                  </Button>
                  <Button type="button" onClick={() => void handleSavePermissions()} disabled={permBusy}>
                    {permBusy ? "Đang lưu…" : "Lưu phân quyền"}
                  </Button>
                </div>
              </>
            )}
          </div>
        </Modal>
      )}

      {supportPerson && (
        <Modal title="Hỗ trợ & trạng thái tài khoản" onClose={() => setSupportPerson(null)}>
          <form className="stack" onSubmit={handleSupportSubmit}>
            <div className="form-note">
              <strong>{supportPerson.fullName}</strong>
              <p>
                {ROLE_LABELS[supportPerson.roleCode]} ·{" "}
                {USER_STATUS_META[supportPerson.status].label}
                {supportPerson.pinLocked ? " · PIN đang bị khóa" : ""}
              </p>
            </div>
            <label className="field">
              Thao tác
              <select
                value={supportAction}
                onChange={(e) => {
                  setSupportAction(e.target.value as SupportAction);
                  setSupportError("");
                  setSupportFields({});
                }}
              >
                {availableSupportActions(supportPerson).map((opt) => (
                  <option value={opt.value} key={opt.value}>
                    {opt.label}
                  </option>
                ))}
              </select>
            </label>

            {supportAction === "reset-password" && (
              <>
                <Field
                  label="Mật khẩu tạm mới"
                  name="temporaryPassword"
                  type="password"
                  value={tempPassword}
                  onChange={(e) => setTempPassword(e.target.value)}
                  error={supportFields.temporaryPassword}
                  required
                />
                <Field
                  label="Xác nhận mật khẩu tạm"
                  name="confirmTemporaryPassword"
                  type="password"
                  value={confirmTempPassword}
                  onChange={(e) => setConfirmTempPassword(e.target.value)}
                  error={supportFields.confirmTemporaryPassword}
                  required
                />
              </>
            )}

            {supportAction === "lock" && (
              <p className="form-note">
                Tài khoản sẽ bị khóa và toàn bộ phiên đăng nhập hiện tại sẽ bị thu hồi ngay lập tức.
              </p>
            )}
            {supportAction === "disable" && (
              <p className="form-note">
                Ngừng hoạt động vĩnh viễn tài khoản để giữ lịch sử truy vết. Thao tác này không thể hoàn tác.
              </p>
            )}
            {supportAction === "reset-pin" && (
              <p className="form-note">
                Mã PIN hiện tại sẽ bị xóa; nhân viên cần thiết lập PIN mới ở lần đăng nhập kế tiếp.
              </p>
            )}
            {supportAction === "unlock" && (
              <p className="form-note">
                Mở khóa tài khoản và đặt lại bộ đếm khóa PIN (nếu đang khóa).
              </p>
            )}

            {supportError && (
              <p className="form-error" role="alert">
                {supportError}
              </p>
            )}

            <div className="form-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setSupportPerson(null)}
                disabled={supportBusy}
              >
                Hủy
              </Button>
              <Button
                variant={supportAction === "disable" || supportAction === "lock" ? "danger" : "primary"}
                disabled={supportBusy}
              >
                {supportBusy ? "Đang xử lý…" : "Xác nhận"}
              </Button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}

export function StoresScreen() {
  const { user } = useSession();
  const businessName = user?.tenant?.businessName ?? user?.businessName ?? "Hộ kinh doanh RagPOS";
  const tenantId = user?.tenantId ?? "—";

  return (
    <>
      <PageHeading
        title="Thông tin hộ kinh doanh"
        description="Thông tin hộ kinh doanh hiện tại trong hệ thống."
      />
      <section className="panel panel-body stack" style={{ maxWidth: 700 }}>
        <dl className="detail-grid">
          <div>
            <dt>Tên hộ kinh doanh</dt>
            <dd>{businessName}</dd>
          </div>
          <div>
            <dt>Mã hộ kinh doanh (Tenant ID)</dt>
            <dd>{tenantId}</dd>
          </div>
          <div>
            <dt>Trạng thái</dt>
            <dd>
              <Badge tone="green">Đang hoạt động</Badge>
            </dd>
          </div>
        </dl>
        <p className="form-note">
          Phiên bản hiện tại vận hành theo mô hình 1 hộ kinh doanh. Tính năng quản lý nhiều chi nhánh đang được phát triển cho phiên bản tiếp theo.
        </p>
        <div className="row wrap">
          <Link className="button button-secondary" href="/staff">
            Quản lý nhân sự
          </Link>
          <Link className="button button-secondary" href="/account">
            Hồ sơ tài khoản
          </Link>
        </div>
      </section>
    </>
  );
}

type AdminTab = "tenants" | "policies" | "audit";
type TenantModalMode = "edit" | "approve" | "lock" | "unlock";

export function AdminScreen() {
  const { hasPermission, notify } = useSession();
  const canTenants = hasPermission("tenant.manage");
  const canPolicies = hasPermission("policy.manage");
  const canAudit = hasPermission("audit.view.system");

  const defaultTab: AdminTab = canTenants ? "tenants" : canPolicies ? "policies" : "audit";
  const [activeTab, setActiveTab] = useState<AdminTab>(defaultTab);

  // Tenants state
  const [tenants, setTenants] = useState<TenantSummary[]>([]);
  const [tenantsLoading, setTenantsLoading] = useState(canTenants);
  const [tenantsError, setTenantsError] = useState("");
  const [tenantSearch, setTenantSearch] = useState("");
  const [tenantStatus, setTenantStatus] = useState<TenantStatus | "">("");
  const [tenantReloadTick, setTenantReloadTick] = useState(0);

  const [selectedTenant, setSelectedTenant] = useState<TenantSummary | null>(null);
  const [tenantModalMode, setTenantModalMode] = useState<TenantModalMode>("edit");
  const [tenantBusy, setTenantBusy] = useState(false);
  const [tenantModalError, setTenantModalError] = useState("");
  const [tenantModalFields, setTenantModalFields] = useState<Record<string, string>>({});
  const [expiresAtInput, setExpiresAtInput] = useState("");
  const [clearExpiresAt, setClearExpiresAt] = useState(false);

  // Security policies state
  const [policyResponse, setPolicyResponse] = useState<SecurityPoliciesResponse | null>(null);
  const [policyDraft, setPolicyDraft] = useState<Record<SecurityPolicyKey, number | boolean>>(() => {
    const init = {} as Record<SecurityPolicyKey, number | boolean>;
    for (const meta of SECURITY_POLICY_META) {
      init[meta.key] = meta.defaultValue;
    }
    return init;
  });
  const [policiesLoading, setPoliciesLoading] = useState(false);
  const [policiesBusy, setPoliciesBusy] = useState(false);
  const [policiesError, setPoliciesError] = useState("");
  const [policiesTick, setPoliciesTick] = useState(0);

  // Audit logs state
  const [auditPage, setAuditPage] = useState<AuditLogPage | null>(null);
  const [auditLoading, setAuditLoading] = useState(false);
  const [auditError, setAuditError] = useState("");
  const [auditActionInput, setAuditActionInput] = useState("");
  const [auditResultInput, setAuditResultInput] = useState<AuditResult | "">("");
  const [auditTenantInput, setAuditTenantInput] = useState("");
  const [auditFilters, setAuditFilters] = useState<{
    action: string;
    result: AuditResult | "";
    tenantId: string;
    page: number;
  }>({ action: "", result: "", tenantId: "", page: 0 });
  const [selectedAudit, setSelectedAudit] = useState<AuditLogEntry | null>(null);

  useEffect(() => {
    if (!canTenants || activeTab !== "tenants") return;
    let cancelled = false;
    managementApi
      .listTenants({
        status: tenantStatus || undefined,
        search: tenantSearch || undefined,
      })
      .then((items) => {
        if (!cancelled) {
          setTenants(items);
          setTenantsError("");
        }
      })
      .catch((err) => {
        if (!cancelled) setTenantsError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setTenantsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [canTenants, activeTab, tenantStatus, tenantSearch, tenantReloadTick]);

  useEffect(() => {
    if (!canPolicies || activeTab !== "policies") return;
    let cancelled = false;
    managementApi
      .getSecurityPolicies()
      .then((res) => {
        if (cancelled) return;
        setPolicyResponse(res);
        const next = {} as Record<SecurityPolicyKey, number | boolean>;
        for (const meta of SECURITY_POLICY_META) {
          next[meta.key] = res.effective[meta.effectiveField];
        }
        setPolicyDraft(next);
        setPoliciesError("");
      })
      .catch((err) => {
        if (!cancelled) setPoliciesError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setPoliciesLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [canPolicies, activeTab, policiesTick]);

  useEffect(() => {
    if (!canAudit || activeTab !== "audit") return;
    let cancelled = false;
    managementApi
      .queryAuditLogs({
        action: auditFilters.action || undefined,
        result: auditFilters.result || undefined,
        tenantId: auditFilters.tenantId || undefined,
        page: auditFilters.page,
        size: 20,
      })
      .then((res) => {
        if (!cancelled) {
          setAuditPage(res);
          setAuditError("");
        }
      })
      .catch((err) => {
        if (!cancelled) setAuditError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setAuditLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [canAudit, activeTab, auditFilters]);

  function openTenantModal(tenant: TenantSummary, mode: TenantModalMode) {
    setSelectedTenant(tenant);
    setTenantModalMode(mode);
    setTenantModalError("");
    setTenantModalFields({});
    setExpiresAtInput(toLocalDateTimeInput(tenant.serviceExpiresAt));
    setClearExpiresAt(false);
  }

  async function handleTenantSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selectedTenant) return;
    setTenantBusy(true);
    setTenantModalError("");
    setTenantModalFields({});
    try {
      if (tenantModalMode === "approve") {
        await managementApi.approveTenant(
          selectedTenant.tenantId,
          toIsoFromLocalInput(expiresAtInput),
        );
        notify(`Đã phê duyệt hộ kinh doanh ${selectedTenant.businessName}.`);
      } else if (tenantModalMode === "lock") {
        await managementApi.lockTenant(selectedTenant.tenantId);
        notify(`Đã khóa hộ kinh doanh ${selectedTenant.businessName} và thu hồi toàn bộ phiên.`);
      } else if (tenantModalMode === "unlock") {
        await managementApi.unlockTenant(
          selectedTenant.tenantId,
          toIsoFromLocalInput(expiresAtInput),
        );
        notify(`Đã mở khóa hộ kinh doanh ${selectedTenant.businessName}.`);
      } else {
        const data = new FormData(event.currentTarget);
        const businessName = String(data.get("businessName") ?? "").trim();
        const phone = String(data.get("phone") ?? "").trim();
        const address = String(data.get("address") ?? "").trim();
        await managementApi.updateTenant(selectedTenant.tenantId, {
          businessName,
          phone: phone || null,
          address: address || null,
          serviceExpiresAt: clearExpiresAt ? null : toIsoFromLocalInput(expiresAtInput),
          clearServiceExpiresAt: clearExpiresAt,
        });
        notify(`Đã cập nhật thông tin ${businessName}.`);
      }
      setSelectedTenant(null);
      setTenantsLoading(true);
      setTenantReloadTick((n) => n + 1);
    } catch (err) {
      setTenantModalError(errorMessage(err));
      setTenantModalFields(fieldErrors(err));
    } finally {
      setTenantBusy(false);
    }
  }

  async function handleSavePolicies(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setPoliciesBusy(true);
    setPoliciesError("");
    try {
      const updated = await managementApi.updateSecurityPolicies(policyDraft);
      setPolicyResponse(updated);
      const next = {} as Record<SecurityPolicyKey, number | boolean>;
      for (const meta of SECURITY_POLICY_META) {
        next[meta.key] = updated.effective[meta.effectiveField];
      }
      setPolicyDraft(next);
      notify("Đã lưu cấu hình chính sách bảo mật hệ thống.");
    } catch (err) {
      setPoliciesError(errorMessage(err));
    } finally {
      setPoliciesBusy(false);
    }
  }

  const pendingCount = useMemo(
    () => tenants.filter((item) => item.status === "PENDING").length,
    [tenants],
  );

  const latestPolicyUpdate = useMemo(() => {
    const timestamps = (policyResponse?.entries ?? [])
      .map((entry) => entry.updatedAt)
      .filter((v): v is string => Boolean(v))
      .sort();
    return timestamps.at(-1) ?? null;
  }, [policyResponse]);

  return (
    <>
      <PageHeading
        title="Quản trị hệ thống"
        description="Quản lý hộ kinh doanh, chính sách bảo mật toàn hệ thống và nhật ký kiểm toán."
      />

      <div className="tabs">
        {canTenants && (
          <button
            type="button"
            className={activeTab === "tenants" ? "selected" : ""}
            onClick={() => {
              setTenantsLoading(true);
              setActiveTab("tenants");
            }}
          >
            Hộ kinh doanh{" "}
            {pendingCount > 0 && <Badge tone="amber">{pendingCount} chờ duyệt</Badge>}
          </button>
        )}
        {canPolicies && (
          <button
            type="button"
            className={activeTab === "policies" ? "selected" : ""}
            onClick={() => {
              setPoliciesLoading(true);
              setActiveTab("policies");
              setPoliciesTick((n) => n + 1);
            }}
          >
            Chính sách bảo mật
          </button>
        )}
        {canAudit && (
          <button
            type="button"
            className={activeTab === "audit" ? "selected" : ""}
            onClick={() => {
              setAuditLoading(true);
              setActiveTab("audit");
            }}
          >
            Nhật ký kiểm toán
          </button>
        )}
      </div>

      {activeTab === "tenants" && canTenants && (
        <section className="panel">
          <div className="panel-toolbar">
            <SearchInput
              value={tenantSearch}
              onChange={(value) => {
                setTenantsLoading(true);
                setTenantSearch(value);
              }}
              placeholder="Tìm theo tên gian hàng, mã số thuế, SĐT..."
            />
            <select
              aria-label="Trạng thái hộ kinh doanh"
              value={tenantStatus}
              onChange={(e) => {
                setTenantsLoading(true);
                setTenantStatus(e.target.value as TenantStatus | "");
              }}
            >
              <option value="">Tất cả trạng thái</option>
              <option value="PENDING">Chờ phê duyệt</option>
              <option value="ACTIVE">Hoạt động</option>
              <option value="LOCKED">Bị khóa</option>
              <option value="EXPIRED">Hết hạn</option>
            </select>
            <Button
              type="button"
              variant="secondary"
              disabled={tenantsLoading}
              onClick={() => {
                setTenantsLoading(true);
                setTenantReloadTick((n) => n + 1);
              }}
            >
              Tải lại
            </Button>
          </div>

          {tenantsError && (
            <div className="panel-body">
              <p className="form-error" role="alert">
                {tenantsError}
              </p>
            </div>
          )}

          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Hộ kinh doanh &amp; MST</th>
                  <th>Liên hệ</th>
                  <th>Hết hạn dịch vụ</th>
                  <th>Trạng thái</th>
                  <th>Ngày tạo</th>
                  <th>Hành động</th>
                </tr>
              </thead>
              <tbody>
                {tenants.map((item) => {
                  const statusMeta = TENANT_STATUS_META[item.status];
                  return (
                    <tr key={item.tenantId}>
                      <td>
                        <strong>{item.businessName}</strong>
                        <p className="subtle">MST: {item.taxCode}</p>
                      </td>
                      <td>
                        <span>{item.phone ?? "—"}</span>
                        <p className="subtle">{item.address ?? "Chưa cập nhật địa chỉ"}</p>
                      </td>
                      <td>
                        {item.serviceExpiresAt ? formatDateTime(item.serviceExpiresAt) : "Không giới hạn"}
                      </td>
                      <td>
                        <Badge tone={statusMeta.tone}>{statusMeta.label}</Badge>
                      </td>
                      <td>{formatDate(item.createdAt)}</td>
                      <td>
                        <div className="table-actions">
                          {item.status === "PENDING" && (
                            <button
                              type="button"
                              onClick={() => openTenantModal(item, "approve")}
                            >
                              Phê duyệt
                            </button>
                          )}
                          {item.status === "ACTIVE" && (
                            <button
                              type="button"
                              onClick={() => openTenantModal(item, "lock")}
                            >
                              Khóa hộ
                            </button>
                          )}
                          {(item.status === "LOCKED" || item.status === "EXPIRED") && (
                            <button
                              type="button"
                              onClick={() => openTenantModal(item, "unlock")}
                            >
                              Mở khóa / Gia hạn
                            </button>
                          )}
                          <button type="button" onClick={() => openTenantModal(item, "edit")}>
                            Chỉnh sửa
                          </button>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>

          {!tenantsLoading && !tenants.length && (
            <EmptyState text="Không tìm thấy hộ kinh doanh phù hợp." />
          )}
          <div className="pagination">
            {tenantsLoading ? "Đang tải danh sách hộ kinh doanh…" : `Hiển thị ${tenants.length} hộ kinh doanh`}
          </div>
        </section>
      )}

      {activeTab === "policies" && canPolicies && (
        <section className="panel panel-body stack" style={{ maxWidth: 760 }}>
          <div className="row between wrap">
            <div>
              <strong>Cấu hình bảo mật toàn hệ thống</strong>
              <p className="subtle">
                {latestPolicyUpdate
                  ? `Cập nhật gần nhất: ${formatDateTime(latestPolicyUpdate)}`
                  : "Đang áp dụng cấu hình mặc định hoặc đã lưu."}
              </p>
            </div>
            <Button
              type="button"
              variant="secondary"
              disabled={policiesLoading}
              onClick={() => {
                setPoliciesLoading(true);
                setPoliciesTick((n) => n + 1);
              }}
            >
              Tải lại
            </Button>
          </div>

          {policiesLoading && <p className="muted">Đang tải chính sách bảo mật…</p>}
          {policiesError && (
            <p className="form-error" role="alert">
              {policiesError}
            </p>
          )}

          {!policiesLoading && (
            <form className="stack" onSubmit={handleSavePolicies}>
              {SECURITY_POLICY_META.map((meta) => {
                const value = policyDraft[meta.key];
                if (meta.kind === "boolean") {
                  return (
                    <label key={meta.key} className="row">
                      <input
                        type="checkbox"
                        checked={Boolean(value)}
                        onChange={(e) =>
                          setPolicyDraft((prev) => ({
                            ...prev,
                            [meta.key]: e.target.checked,
                          }))
                        }
                      />
                      <span>
                        {meta.label} <small className="subtle">({meta.key})</small>
                      </span>
                    </label>
                  );
                }
                return (
                  <Field
                    key={meta.key}
                    label={`${meta.label} (${meta.min}–${meta.max})`}
                    type="number"
                    min={meta.min}
                    max={meta.max}
                    value={String(value)}
                    onChange={(e) => {
                      const num = Number.parseInt(e.target.value, 10);
                      setPolicyDraft((prev) => ({
                        ...prev,
                        [meta.key]: Number.isNaN(num) ? (meta.min ?? 0) : num,
                      }));
                    }}
                    required
                  />
                );
              })}

              <div className="form-actions">
                <Button disabled={policiesBusy}>
                  {policiesBusy ? "Đang lưu…" : "Lưu cấu hình"}
                </Button>
              </div>
            </form>
          )}
        </section>
      )}

      {activeTab === "audit" && canAudit && (
        <section className="panel">
          <form
            className="panel-toolbar"
            onSubmit={(e) => {
              e.preventDefault();
              setAuditLoading(true);
              setAuditFilters({
                action: auditActionInput.trim(),
                result: auditResultInput,
                tenantId: auditTenantInput.trim(),
                page: 0,
              });
            }}
          >
            <SearchInput
              value={auditActionInput}
              onChange={setAuditActionInput}
              placeholder="Lọc theo mã hành động (VD: LOGIN, TENANT_APPROVED)..."
            />
            <input
              aria-label="Lọc theo Tenant ID"
              placeholder="Tenant ID (UUID)"
              value={auditTenantInput}
              onChange={(e) => setAuditTenantInput(e.target.value)}
            />
            <select
              aria-label="Kết quả kiểm toán"
              value={auditResultInput}
              onChange={(e) => setAuditResultInput(e.target.value as AuditResult | "")}
            >
              <option value="">Tất cả kết quả</option>
              <option value="SUCCEEDED">Thành công (SUCCEEDED)</option>
              <option value="FAILED">Thất bại (FAILED)</option>
            </select>
            <Button type="submit" disabled={auditLoading}>
              Lọc
            </Button>
            <Button
              type="button"
              variant="secondary"
              disabled={auditLoading}
              onClick={() => {
                setAuditActionInput("");
                setAuditResultInput("");
                setAuditTenantInput("");
                setAuditLoading(true);
                setAuditFilters({ action: "", result: "", tenantId: "", page: 0 });
              }}
            >
              Đặt lại
            </Button>
          </form>

          {auditError && (
            <div className="panel-body">
              <p className="form-error" role="alert">
                {auditError}
              </p>
            </div>
          )}

          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Thời điểm</th>
                  <th>Hành động</th>
                  <th>Kết quả</th>
                  <th>Dịch vụ</th>
                  <th>Tenant / Tác nhân</th>
                  <th>Chi tiết</th>
                </tr>
              </thead>
              <tbody>
                {(auditPage?.items ?? []).map((entry) => (
                  <tr key={entry.auditId}>
                    <td>{formatDateTime(entry.occurredAt)}</td>
                    <td>
                      <strong>{entry.action}</strong>
                    </td>
                    <td>
                      <Badge tone={entry.result === "SUCCEEDED" ? "green" : "red"}>
                        {entry.result}
                      </Badge>
                    </td>
                    <td>{entry.sourceService ?? "—"}</td>
                    <td>
                      <span className="subtle">Tenant: {entry.tenantId ?? "—"}</span>
                      <p className="subtle">Actor: {entry.actorUserId ?? "—"}</p>
                    </td>
                    <td>
                      {entry.details ? (
                        <button type="button" onClick={() => setSelectedAudit(entry)}>
                          Xem JSON
                        </button>
                      ) : (
                        "—"
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>

          {!auditLoading && !(auditPage?.items.length ?? 0) && (
            <EmptyState text="Không có bản ghi nhật ký kiểm toán phù hợp." />
          )}

          <div className="pagination row between">
            <span>
              {auditLoading
                ? "Đang tải nhật ký kiểm toán…"
                : `Trang ${(auditPage?.page ?? 0) + 1} / ${Math.max(auditPage?.totalPages ?? 1, 1)} · Tổng ${auditPage?.totalElements ?? 0} bản ghi`}
            </span>
            <div className="row">
              <Button
                type="button"
                variant="secondary"
                disabled={auditLoading || (auditPage?.page ?? 0) <= 0}
                onClick={() => {
                  setAuditLoading(true);
                  setAuditFilters((prev) => ({ ...prev, page: Math.max(0, prev.page - 1) }));
                }}
              >
                Trang trước
              </Button>
              <Button
                type="button"
                variant="secondary"
                disabled={
                  auditLoading ||
                  !auditPage ||
                  auditPage.page + 1 >= auditPage.totalPages
                }
                onClick={() => {
                  setAuditLoading(true);
                  setAuditFilters((prev) => ({ ...prev, page: prev.page + 1 }));
                }}
              >
                Trang sau
              </Button>
            </div>
          </div>
        </section>
      )}

      {selectedTenant && (
        <Modal
          title={
            tenantModalMode === "edit"
              ? "Chỉnh sửa hộ kinh doanh"
              : tenantModalMode === "approve"
                ? "Phê duyệt hộ kinh doanh"
                : tenantModalMode === "lock"
                  ? "Khóa hộ kinh doanh"
                  : "Mở khóa / Gia hạn hộ kinh doanh"
          }
          onClose={() => setSelectedTenant(null)}
        >
          <form className="stack" onSubmit={handleTenantSubmit}>
            <div className="form-note">
              <strong>{selectedTenant.businessName}</strong>
              <p>MST: {selectedTenant.taxCode}</p>
            </div>

            {tenantModalMode === "edit" && (
              <>
                <Field
                  label="Tên hộ kinh doanh"
                  name="businessName"
                  defaultValue={selectedTenant.businessName}
                  error={tenantModalFields.businessName}
                  required
                />
                <Field
                  label="Số điện thoại"
                  name="phone"
                  defaultValue={selectedTenant.phone ?? ""}
                  error={tenantModalFields.phone}
                />
                <Field
                  label="Địa chỉ"
                  name="address"
                  defaultValue={selectedTenant.address ?? ""}
                  error={tenantModalFields.address}
                />
                <Field
                  label="Ngày hết hạn dịch vụ (tùy chọn)"
                  name="serviceExpiresAt"
                  type="datetime-local"
                  value={expiresAtInput}
                  disabled={clearExpiresAt}
                  onChange={(e) => setExpiresAtInput(e.target.value)}
                  error={tenantModalFields.serviceExpiresAt}
                />
                <label className="row">
                  <input
                    type="checkbox"
                    checked={clearExpiresAt}
                    onChange={(e) => setClearExpiresAt(e.target.checked)}
                  />
                  <span>Xóa ngày hết hạn (không giới hạn thời gian)</span>
                </label>
              </>
            )}

            {(tenantModalMode === "approve" || tenantModalMode === "unlock") && (
              <Field
                label="Ngày hết hạn dịch vụ (tùy chọn)"
                name="serviceExpiresAt"
                type="datetime-local"
                value={expiresAtInput}
                onChange={(e) => setExpiresAtInput(e.target.value)}
                error={tenantModalFields.serviceExpiresAt}
              />
            )}

            {tenantModalMode === "lock" && (
              <p className="form-note">
                Khóa hộ kinh doanh sẽ thu hồi ngay lập tức toàn bộ phiên đăng nhập của chủ hộ và nhân viên thuộc hộ này.
              </p>
            )}

            {tenantModalError && (
              <p className="form-error" role="alert">
                {tenantModalError}
              </p>
            )}

            <div className="form-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setSelectedTenant(null)}
                disabled={tenantBusy}
              >
                Hủy
              </Button>
              <Button
                variant={tenantModalMode === "lock" ? "danger" : "primary"}
                disabled={tenantBusy}
              >
                {tenantBusy ? "Đang xử lý…" : "Xác nhận"}
              </Button>
            </div>
          </form>
        </Modal>
      )}

      {selectedAudit && (
        <Modal title={`Chi tiết nhật ký · ${selectedAudit.action}`} onClose={() => setSelectedAudit(null)}>
          <div className="stack">
            <p className="subtle">
              Audit ID: {selectedAudit.auditId} · {formatDateTime(selectedAudit.occurredAt)}
            </p>
            <pre
              style={{
                background: "#0f172a",
                color: "#e2e8f0",
                padding: 12,
                borderRadius: 8,
                overflowX: "auto",
                fontSize: 13,
              }}
            >
              {JSON.stringify(selectedAudit.details, null, 2)}
            </pre>
            <div className="form-actions">
              <Button type="button" variant="secondary" onClick={() => setSelectedAudit(null)}>
                Đóng
              </Button>
            </div>
          </div>
        </Modal>
      )}
    </>
  );
}

const PIN_ENABLED_ROLES = new Set<RoleCode>(["MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF"]);

export function TenantAuditScreen() {
  const [auditPage, setAuditPage] = useState<AuditLogPage | null>(null);
  const [auditLoading, setAuditLoading] = useState(true);
  const [auditError, setAuditError] = useState("");
  const [auditActionInput, setAuditActionInput] = useState("");
  const [auditResultInput, setAuditResultInput] = useState<AuditResult | "">("");
  const [auditFilters, setAuditFilters] = useState<{
    action: string;
    result: AuditResult | "";
    page: number;
  }>({ action: "", result: "", page: 0 });
  const [selectedAudit, setSelectedAudit] = useState<AuditLogEntry | null>(null);

  useEffect(() => {
    let cancelled = false;
    managementApi
      .queryTenantAuditLogs({
        action: auditFilters.action || undefined,
        result: auditFilters.result || undefined,
        page: auditFilters.page,
        size: 20,
      })
      .then((res) => {
        if (!cancelled) {
          setAuditPage(res);
          setAuditError("");
        }
      })
      .catch((err) => {
        if (!cancelled) setAuditError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setAuditLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [auditFilters]);

  return (
    <>
      <PageHeading
        title="Nhật ký bảo mật"
        description="Tra cứu các sự kiện đăng nhập, phân quyền và quản lý nhân sự trong phạm vi hộ kinh doanh."
      />
      <PersonnelTabs active="audit" />
      <section className="panel">
        <form
          className="panel-toolbar"
          onSubmit={(e) => {
            e.preventDefault();
            setAuditLoading(true);
            setAuditFilters({
              action: auditActionInput.trim(),
              result: auditResultInput,
              page: 0,
            });
          }}
        >
          <SearchInput
            value={auditActionInput}
            onChange={setAuditActionInput}
            placeholder="Lọc theo mã hành động (VD: LOGIN, STAFF_CREATE)..."
          />
          <select
            aria-label="Kết quả kiểm toán"
            value={auditResultInput}
            onChange={(e) => setAuditResultInput(e.target.value as AuditResult | "")}
          >
            <option value="">Tất cả kết quả</option>
            <option value="SUCCEEDED">Thành công (SUCCEEDED)</option>
            <option value="FAILED">Thất bại (FAILED)</option>
          </select>
          <Button type="submit" disabled={auditLoading}>
            Lọc
          </Button>
          <Button
            type="button"
            variant="secondary"
            disabled={auditLoading}
            onClick={() => {
              setAuditActionInput("");
              setAuditResultInput("");
              setAuditLoading(true);
              setAuditFilters({ action: "", result: "", page: 0 });
            }}
          >
            Đặt lại
          </Button>
        </form>

        {auditError && (
          <div className="panel-body">
            <p className="form-error" role="alert">
              {auditError}
            </p>
          </div>
        )}

        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Thời điểm</th>
                <th>Hành động</th>
                <th>Kết quả</th>
                <th>Dịch vụ</th>
                <th>Tác nhân</th>
                <th>Chi tiết</th>
              </tr>
            </thead>
            <tbody>
              {(auditPage?.items ?? []).map((entry) => (
                <tr key={entry.auditId}>
                  <td>{formatDateTime(entry.occurredAt)}</td>
                  <td>
                    <strong>{entry.action}</strong>
                  </td>
                  <td>
                    <Badge tone={entry.result === "SUCCEEDED" ? "green" : "red"}>
                      {entry.result}
                    </Badge>
                  </td>
                  <td>{entry.sourceService ?? "—"}</td>
                  <td>
                    <span className="subtle">Actor: {entry.actorUserId ?? "—"}</span>
                    <p className="subtle">Target: {entry.targetUserId ?? "—"}</p>
                  </td>
                  <td>
                    {entry.details ? (
                      <button type="button" onClick={() => setSelectedAudit(entry)}>
                        Xem JSON
                      </button>
                    ) : (
                      "—"
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        {!auditLoading && !(auditPage?.items.length ?? 0) && (
          <EmptyState text="Không có bản ghi nhật ký bảo mật phù hợp." />
        )}

        <div className="pagination row between">
          <span>
            {auditLoading
              ? "Đang tải nhật ký bảo mật…"
              : `Trang ${(auditPage?.page ?? 0) + 1} / ${Math.max(auditPage?.totalPages ?? 1, 1)} · Tổng ${auditPage?.totalElements ?? 0} bản ghi`}
          </span>
          <div className="row">
            <Button
              type="button"
              variant="secondary"
              disabled={auditLoading || (auditPage?.page ?? 0) <= 0}
              onClick={() => {
                setAuditLoading(true);
                setAuditFilters((prev) => ({ ...prev, page: Math.max(0, prev.page - 1) }));
              }}
            >
              Trang trước
            </Button>
            <Button
              type="button"
              variant="secondary"
              disabled={
                auditLoading ||
                !auditPage ||
                auditPage.page + 1 >= auditPage.totalPages
              }
              onClick={() => {
                setAuditLoading(true);
                setAuditFilters((prev) => ({ ...prev, page: prev.page + 1 }));
              }}
            >
              Trang sau
            </Button>
          </div>
        </div>
      </section>

      {selectedAudit && (
        <Modal title={`Chi tiết nhật ký · ${selectedAudit.action}`} onClose={() => setSelectedAudit(null)}>
          <div className="stack">
            <p className="subtle">
              Audit ID: {selectedAudit.auditId} · {formatDateTime(selectedAudit.occurredAt)}
            </p>
            <pre
              style={{
                background: "#0f172a",
                color: "#e2e8f0",
                padding: 12,
                borderRadius: 8,
                overflowX: "auto",
                fontSize: 13,
              }}
            >
              {JSON.stringify(selectedAudit.details, null, 2)}
            </pre>
            <div className="form-actions">
              <Button type="button" variant="secondary" onClick={() => setSelectedAudit(null)}>
                Đóng
              </Button>
            </div>
          </div>
        </Modal>
      )}
    </>
  );
}

export function AccountScreen() {
  const { user, hasPermission } = useSession();
  if (!user) return null;

  const tenantLabel =
    user.tenant?.businessName ??
    user.businessName ??
    (user.role === "SYSTEM_ADMIN" ? "Hệ thống RagPOS" : "—");

  return (
    <>
      <PageHeading
        title="Hồ sơ tài khoản"
        description="Thông tin tài khoản, vai trò và quyền hiệu lực."
      />
      <section className="panel panel-body stack" style={{ maxWidth: 740 }}>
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
            <dd>{user.email ?? "Chưa cập nhật"}</dd>
          </div>
          <div>
            <dt>Số điện thoại</dt>
            <dd>{user.phone ?? "Chưa cập nhật"}</dd>
          </div>
          <div>
            <dt>Hộ kinh doanh</dt>
            <dd>{tenantLabel}</dd>
          </div>
          <div>
            <dt>Yêu cầu bảo mật</dt>
            <dd className="row wrap">
              <Badge tone={user.mustChangePassword ? "amber" : "green"}>
                {user.mustChangePassword ? "Cần đổi mật khẩu" : "Mật khẩu hợp lệ"}
              </Badge>
              {PIN_ENABLED_ROLES.has(user.role) && (
                <Badge tone={user.mustSetupPin ? "amber" : "green"}>
                  {user.mustSetupPin ? "Chưa thiết lập PIN" : "Đã thiết lập PIN"}
                </Badge>
              )}
            </dd>
          </div>
        </dl>

        <div className="stack">
          <strong>Quyền hiệu lực ({user.permissions.length})</strong>
          <div className="row wrap">
            {user.permissions.length ? (
              user.permissions.map((perm) => (
                <Badge key={perm} tone="blue">
                  {perm}
                </Badge>
              ))
            ) : (
              <span className="muted">Không có quyền bổ sung.</span>
            )}
          </div>
        </div>

        <div className="row wrap">
          <Link className="button button-primary" href="/account/change-password">
            Đổi mật khẩu
          </Link>
          {PIN_ENABLED_ROLES.has(user.role) && (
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
