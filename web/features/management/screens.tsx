"use client";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Modal,
  PageHeading,
  SearchInput,
} from "@/components/ui";
import { useDemo } from "@/features/demo/provider";
import { ROLE_LABELS } from "@/features/demo/data";
import { formatDate, normalizeText } from "@/lib/format";
import type { Staff, Tenant } from "@/types/ragpos";
function PersonnelTabs({ stores = false }: { stores?: boolean }) {
  return (
    <div className="tabs">
      <Link className={!stores ? "selected" : ""} href="/staff">
        Danh sách nhân viên
      </Link>
      <Link className={stores ? "selected" : ""} href="/stores">
        Danh sách chi nhánh
      </Link>
    </div>
  );
}
export function StaffScreen({
  supportOnly = false,
}: {
  supportOnly?: boolean;
}) {
  const { staff, setStaff, stores, role, notify } = useDemo();
  const [search, setSearch] = useState("");
  const [store, setStore] = useState("");
  const [adding, setAdding] = useState(false);
  const [selected, setSelected] = useState<Staff | null>(null);
  const [action, setAction] = useState("pin");
  const [error, setError] = useState("");
  const matches = staff.filter(
    (person) =>
      normalizeText(`${person.id} ${person.name} ${person.email}`).includes(
        normalizeText(search),
      ) &&
      (!store || person.storeId === store),
  );
  const canManage = (person: Staff) =>
    role === "owner" || (role === "manager" && person.role !== "manager");
  function add(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const email = String(data.get("email")).trim();
    if (
      staff.some((item) => item.email.toLowerCase() === email.toLowerCase())
    ) {
      setError("Email nhân viên đã tồn tại.");
      return;
    }
    setStaff((items) => [
      ...items,
      {
        id: `NV-${String(items.length + 1).padStart(3, "0")}`,
        name: String(data.get("name")).trim(),
        email,
        role: String(data.get("role")) as Staff["role"],
        storeId: String(data.get("store")),
        active: true,
      },
    ]);
    setAdding(false);
    notify(
      "Đã thêm nhân viên mẫu. Backend sẽ chịu trách nhiệm cấp tài khoản và mật khẩu ban đầu.",
    );
  }
  return (
    <>
      <PageHeading
        title={supportOnly ? "Hỗ trợ tài khoản nhân viên" : "Nhân sự"}
        description={
          supportOnly
            ? "Cấp lại thông tin đăng nhập hoặc mở khóa trong phạm vi được ủy quyền."
            : "Quản lý nhân viên, vai trò và chi nhánh làm việc."
        }
        actions={
          !supportOnly && (
            <Button
              onClick={() => {
                setAdding(true);
                setError("");
              }}
            >
              + Thêm nhân viên
            </Button>
          )
        }
      />
      <PersonnelTabs />
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={setSearch}
            placeholder="Tìm theo mã NV, họ tên..."
          />
          <select
            aria-label="Chi nhánh nhân viên"
            value={store}
            onChange={(e) => setStore(e.target.value)}
          >
            <option value="">Tất cả chi nhánh</option>
            {stores.map((item) => (
              <option value={item.id} key={item.id}>
                {item.name}
              </option>
            ))}
          </select>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Mã NV</th>
                <th>Họ tên</th>
                <th>Vai trò (Role)</th>
                <th>Chi nhánh làm việc</th>
                <th>Trạng thái</th>
                <th>Hành động</th>
              </tr>
            </thead>
            <tbody>
              {matches.map((person) => (
                <tr key={person.id}>
                  <td>{person.id}</td>
                  <td>
                    <strong>{person.name}</strong>
                    <p className="subtle">{person.email}</p>
                  </td>
                  <td>{ROLE_LABELS[person.role]}</td>
                  <td>
                    {stores.find((item) => item.id === person.storeId)?.name}
                  </td>
                  <td>
                    <Badge tone={person.active ? "green" : "gray"}>
                      {person.active ? "Hoạt động" : "Ngừng hoạt động"}
                    </Badge>
                  </td>
                  <td>
                    <div className="table-actions">
                      <button
                        disabled={!canManage(person)}
                        onClick={() => {
                          setSelected(person);
                          setAction("pin");
                        }}
                      >
                        Reset PIN
                      </button>
                      <button
                        disabled={!canManage(person)}
                        onClick={() => {
                          setSelected(person);
                          setAction(person.active ? "lock" : "unlock");
                        }}
                      >
                        {person.active ? "Ngừng hoạt động" : "Mở khóa"}
                      </button>
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!matches.length && <EmptyState />}
        <div className="pagination">Hiển thị {matches.length} nhân viên</div>
      </section>
      <p className="subtle">
        Tài khoản có lịch sử giao dịch được ngừng hoạt động để giữ khả năng truy
        vết. Quản lý không được hỗ trợ tài khoản Quản lý khác.
      </p>
      {adding && (
        <Modal title="Thêm nhân viên" onClose={() => setAdding(false)}>
          <form className="stack" onSubmit={add}>
            <Field
              label="Họ và tên"
              name="name"
              placeholder="Nhập họ tên nhân viên"
              required
            />
            <Field
              label="Email"
              name="email"
              type="email"
              placeholder="Nhập email nhân viên"
              required
            />
            <label className="field">
              Vai trò
              <select name="role">
                <option value="cashier">Thu ngân</option>
                <option value="stock">Nhân viên kho</option>
                {role === "owner" && <option value="manager">Quản lý</option>}
              </select>
            </label>
            <label className="field">
              Chi nhánh làm việc
              <select name="store">
                {stores
                  .filter((item) => item.active)
                  .map((item) => (
                    <option value={item.id} key={item.id}>
                      {item.name}
                    </option>
                  ))}
              </select>
            </label>
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            <div className="form-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setAdding(false)}
              >
                Hủy
              </Button>
              <Button>Thêm nhân viên</Button>
            </div>
          </form>
        </Modal>
      )}
      {selected && (
        <Modal
          title="Hỗ trợ tài khoản nhân viên"
          onClose={() => setSelected(null)}
        >
          <div className="stack">
            <div className="form-note">
              <strong>
                {selected.id} · {selected.name}
              </strong>
              <p>
                {ROLE_LABELS[selected.role]} ·{" "}
                {stores.find((item) => item.id === selected.storeId)?.name}
              </p>
            </div>
            <label className="field">
              Thao tác
              <select
                value={action}
                onChange={(e) => setAction(e.target.value)}
              >
                <option value="pin">Cấp lại mã PIN</option>
                <option value="password">Cấp lại mật khẩu</option>
                <option value="unlock">Mở khóa tài khoản</option>
                <option value="lock">Ngừng hoạt động</option>
              </select>
            </label>
            <p className="muted">
              Xác nhận thao tác trên tài khoản đã chọn. Các yêu cầu cấp lại mật
              khẩu/PIN thật sẽ được Auth Service xử lý.
            </p>
            <div className="form-actions">
              <Button variant="secondary" onClick={() => setSelected(null)}>
                Hủy
              </Button>
              <Button
                disabled={!canManage(selected)}
                onClick={() => {
                  if (action === "lock" || action === "unlock")
                    setStaff((items) =>
                      items.map((item) =>
                        item.id === selected.id
                          ? { ...item, active: action === "unlock" }
                          : item,
                      ),
                    );
                  notify(
                    action === "pin" || action === "password"
                      ? "Đã xác nhận thao tác mẫu. Chưa thay đổi mật khẩu/PIN thật."
                      : "Đã đổi trạng thái tài khoản trong dữ liệu mẫu.",
                  );
                  setSelected(null);
                }}
              >
                Xác nhận
              </Button>
            </div>
          </div>
        </Modal>
      )}
    </>
  );
}
export function StoresScreen() {
  const { stores } = useDemo();
  const [search, setSearch] = useState("");
  const matches = stores.filter((store) =>
    normalizeText(`${store.name} ${store.address}`).includes(
      normalizeText(search),
    ),
  );
  return (
    <>
      <PageHeading
        title="Danh sách chi nhánh"
        description="Thông tin các cửa hàng thuộc hộ kinh doanh."
      />
      <PersonnelTabs stores />
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={setSearch}
            placeholder="Tìm tên hoặc địa chỉ chi nhánh..."
          />
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Chi nhánh</th>
                <th>Địa chỉ</th>
                <th>Số điện thoại</th>
                <th>Trạng thái</th>
              </tr>
            </thead>
            <tbody>
              {matches.map((store) => (
                <tr key={store.id}>
                  <td>
                    <strong>{store.name}</strong>
                  </td>
                  <td>{store.address}</td>
                  <td>{store.phone}</td>
                  <td>
                    <Badge tone={store.active ? "green" : "gray"}>
                      {store.active ? "Hoạt động" : "Ngừng hoạt động"}
                    </Badge>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!matches.length && <EmptyState />}
        <div className="pagination">Hiển thị {matches.length} chi nhánh</div>
      </section>
    </>
  );
}
export function AdminScreen() {
  const { tenants, setTenants, notify } = useDemo();
  const [search, setSearch] = useState("");
  const [status, setStatus] = useState("all");
  const [pendingOnly, setPendingOnly] = useState(false);
  const [selected, setSelected] = useState<Tenant | null>(null);
  const [editing, setEditing] = useState(false);
  const matches = tenants.filter(
    (item) =>
      normalizeText(`${item.id} ${item.name} ${item.owner}`).includes(
        normalizeText(search),
      ) &&
      (pendingOnly
        ? item.status === "pending"
        : status === "all" || item.status === status),
  );
  function updateStatus(item: Tenant, next: Tenant["status"]) {
    setTenants((items) =>
      items.map((tenant) =>
        tenant.id === item.id ? { ...tenant, status: next } : tenant,
      ),
    );
    setSelected(null);
    notify("Đã cập nhật trạng thái hộ kinh doanh trong dữ liệu mẫu.");
  }
  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    setTenants((items) =>
      items.map((item) =>
        item.id === selected?.id
          ? {
              ...item,
              name: String(data.get("name")).trim(),
              owner: String(data.get("owner")).trim(),
            }
          : item,
      ),
    );
    setSelected(null);
    notify("Đã sửa thông tin hộ kinh doanh mẫu.");
  }
  return (
    <>
      <PageHeading
        title="Danh sách Hộ kinh doanh"
        description="Quản lý thông tin và trạng thái tài khoản Hộ kinh doanh."
      />
      <div className="tabs">
        <button
          className={!pendingOnly ? "selected" : ""}
          onClick={() => setPendingOnly(false)}
        >
          Danh sách Hộ kinh doanh
        </button>
        <button
          className={pendingOnly ? "selected" : ""}
          onClick={() => setPendingOnly(true)}
        >
          Duyệt tài khoản mới{" "}
          <Badge tone="amber">
            {tenants.filter((item) => item.status === "pending").length}
          </Badge>
        </button>
      </div>
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={setSearch}
            placeholder="Tìm theo mã Tenant, tên gian hàng..."
          />
          {!pendingOnly && (
            <select
              aria-label="Trạng thái hộ kinh doanh"
              value={status}
              onChange={(e) => setStatus(e.target.value)}
            >
              <option value="all">Tất cả trạng thái</option>
              <option value="active">Hoạt động</option>
              <option value="locked">Bị khóa</option>
              <option value="pending">Chờ phê duyệt</option>
            </select>
          )}
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Mã Tenant</th>
                <th>Tên gian hàng</th>
                <th>Chủ hộ</th>
                <th>Ngày tham gia</th>
                <th>Trạng thái</th>
                <th>Hành động</th>
              </tr>
            </thead>
            <tbody>
              {matches.map((item) => (
                <tr key={item.id}>
                  <td>{item.id}</td>
                  <td>{item.name}</td>
                  <td>{item.owner}</td>
                  <td>{formatDate(item.joined)}</td>
                  <td>
                    <Badge
                      tone={
                        item.status === "pending"
                          ? "amber"
                          : item.status === "locked"
                            ? "red"
                            : "green"
                      }
                    >
                      {item.status === "pending"
                        ? "Chờ phê duyệt"
                        : item.status === "locked"
                          ? "Bị khóa"
                          : "Hoạt động"}
                    </Badge>
                  </td>
                  <td>
                    <div className="table-actions">
                      <button
                        onClick={() => {
                          setSelected(item);
                          setEditing(false);
                        }}
                      >
                        {item.status === "pending"
                          ? "Phê duyệt"
                          : item.status === "locked"
                            ? "Mở khóa"
                            : "Khóa"}
                      </button>
                      <button
                        onClick={() => {
                          setSelected(item);
                          setEditing(true);
                        }}
                      >
                        Sửa
                      </button>
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!matches.length && (
          <EmptyState
            text={
              pendingOnly
                ? "Không có yêu cầu đăng ký đang chờ."
                : "Không tìm thấy hộ kinh doanh."
            }
          />
        )}
        <div className="pagination">
          Hiển thị {matches.length} Hộ kinh doanh
        </div>
      </section>
      {selected && (
        <Modal
          title={
            editing
              ? "Sửa thông tin hộ kinh doanh"
              : selected.status === "pending"
                ? "Phê duyệt đăng ký"
                : "Xác nhận thay đổi trạng thái"
          }
          onClose={() => setSelected(null)}
        >
          {editing ? (
            <form className="stack" onSubmit={save}>
              <Field
                label="Tên gian hàng"
                name="name"
                defaultValue={selected.name}
                required
              />
              <Field
                label="Họ tên Chủ hộ"
                name="owner"
                defaultValue={selected.owner}
                required
              />
              <div className="form-actions">
                <Button
                  type="button"
                  variant="secondary"
                  onClick={() => setSelected(null)}
                >
                  Hủy
                </Button>
                <Button>Lưu</Button>
              </div>
            </form>
          ) : (
            <div className="stack">
              <p>
                {selected.status === "active"
                  ? "Tạm ngừng hoạt động"
                  : "Cho phép hoạt động"}{" "}
                đối với <strong>{selected.name}</strong>?
              </p>
              <p className="form-note">
                Đây là thao tác mẫu. Thu hồi phiên và kiểm tra quyền thật sẽ do
                backend thực hiện.
              </p>
              <div className="form-actions">
                <Button variant="secondary" onClick={() => setSelected(null)}>
                  Hủy
                </Button>
                <Button
                  onClick={() =>
                    updateStatus(
                      selected,
                      selected.status === "active" ? "locked" : "active",
                    )
                  }
                >
                  Xác nhận
                </Button>
              </div>
            </div>
          )}
        </Modal>
      )}
    </>
  );
}
export function AccountScreen() {
  const { role, stores, storeId } = useDemo();
  return (
    <>
      <PageHeading
        title="Hồ sơ tài khoản"
        description="Thông tin tài khoản và thiết lập đăng nhập."
      />
      <section className="panel panel-body stack" style={{ maxWidth: 700 }}>
        <dl className="detail-grid">
          <div>
            <dt>Vai trò đang xem</dt>
            <dd>{ROLE_LABELS[role]}</dd>
          </div>
          <div>
            <dt>Hộ kinh doanh</dt>
            <dd>RagPOS Demo</dd>
          </div>
          <div>
            <dt>Chi nhánh</dt>
            <dd>
              {stores.find((item) => item.id === storeId)?.name ??
                "Tất cả cửa hàng"}
            </dd>
          </div>
          <div>
            <dt>Trạng thái</dt>
            <dd>
              <Badge>Hoạt động</Badge>
            </dd>
          </div>
        </dl>
        <div className="row wrap">
          <Link
            className="button button-primary"
            href="/account/change-password"
          >
            Đổi mật khẩu
          </Link>
          {role !== "owner" && role !== "admin" && (
            <Link className="button button-secondary" href="/setup-pin">
              Thiết lập PIN
            </Link>
          )}
          {(role === "owner" || role === "manager") && (
            <Link className="button button-secondary" href="/staff/support">
              Hỗ trợ tài khoản nhân viên
            </Link>
          )}
        </div>
      </section>
    </>
  );
}
