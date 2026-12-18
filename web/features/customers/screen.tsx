"use client";
import { useEffect, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Icon, Modal, PageHeading, SearchInput } from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { errorMessage, fieldErrors } from "@/lib/api";
import { formatNumber } from "@/lib/format";
import { CUSTOMER_STATUS_LABELS, type Customer, type CustomerStatus } from "@/types/customer";
import { customerApi } from "./api";

const PAGE_SIZE = 20;

/** SRS 2.2.3: customer profiles of the household business; cashiers may look them up, owners/managers edit them. */
export function CustomersScreen() {
  const { notify, hasPermission } = useSession();
  const canManage = hasPermission("customer.manage");
  const [search, setSearch] = useState("");
  const [debounced, setDebounced] = useState("");
  const [status, setStatus] = useState<CustomerStatus | "">("");
  const [page, setPage] = useState(0);
  const [rows, setRows] = useState<Customer[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [reloadKey, setReloadKey] = useState(0);
  const [dialog, setDialog] = useState<"create" | "edit" | null>(null);
  const [selected, setSelected] = useState<Customer | null>(null);

  useEffect(() => {
    const timer = setTimeout(() => setDebounced(search.trim()), 300);
    return () => clearTimeout(timer);
  }, [search]);

  useEffect(() => {
    let cancelled = false;
    customerApi
      .search({ q: debounced, status, page, size: PAGE_SIZE })
      .then((result) => {
        if (cancelled) return;
        setRows(result.items);
        setTotal(result.totalItems);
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
  }, [debounced, status, page, reloadKey]);

  function reload() {
    setLoading(true);
    setError("");
    setReloadKey((key) => key + 1);
  }

  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));

  return (
    <>
      <PageHeading
        title="Khách hàng"
        description="Hồ sơ khách hàng của hộ kinh doanh. Thu ngân chọn khách khi bán để lưu vào đơn; khách vãng lai không cần hồ sơ."
        actions={
          canManage ? (
            <Button
              onClick={() => {
                setSelected(null);
                setDialog("create");
              }}
            >
              <Icon name="plus" size={16} />
              Thêm khách hàng
            </Button>
          ) : undefined
        }
      />
      <section className="panel">
        <div className="panel-heading">
          <h2>Danh sách khách hàng</h2>
          <span className="subtle">{formatNumber(total)} khách hàng</span>
        </div>
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={(value) => {
              setSearch(value);
              setPage(0);
            }}
            placeholder="Tìm theo tên, số điện thoại hoặc email..."
          />
          <select
            aria-label="Trạng thái khách hàng"
            value={status}
            onChange={(e) => {
              setStatus(e.target.value as CustomerStatus | "");
              setPage(0);
            }}
          >
            <option value="">Tất cả trạng thái</option>
            <option value="ACTIVE">{CUSTOMER_STATUS_LABELS.ACTIVE}</option>
            <option value="INACTIVE">{CUSTOMER_STATUS_LABELS.INACTIVE}</option>
          </select>
        </div>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Họ tên</th>
                <th>Số điện thoại</th>
                <th>Email</th>
                <th>Địa chỉ</th>
                <th>Trạng thái</th>
                {canManage && <th>Thao tác</th>}
              </tr>
            </thead>
            <tbody>
              {rows.map((customer) => (
                <tr key={customer.customerId}>
                  <td>
                    <strong>{customer.fullName}</strong>
                  </td>
                  <td>{customer.phone ?? "—"}</td>
                  <td>{customer.email ?? "—"}</td>
                  <td>{customer.address ?? "—"}</td>
                  <td>
                    <Badge tone={customer.status === "ACTIVE" ? "green" : "gray"}>{CUSTOMER_STATUS_LABELS[customer.status]}</Badge>
                  </td>
                  {canManage && (
                    <td>
                      <div className="table-actions">
                        <button
                          onClick={() => {
                            setSelected(customer);
                            setDialog("edit");
                          }}
                        >
                          Sửa
                        </button>
                      </div>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!loading && !rows.length && <EmptyState text="Chưa có khách hàng nào khớp bộ lọc." />}
        <div className="pagination">
          <span>
            {PAGE_SIZE} khách/trang · Trang {page + 1} / {pages}
          </span>
          <div className="row">
            <Button variant="ghost" disabled={page <= 0} onClick={() => setPage(page - 1)}>
              Trước
            </Button>
            <Button variant="ghost" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>
              Sau
            </Button>
          </div>
        </div>
      </section>
      {dialog && (
        <CustomerDialog
          customer={dialog === "edit" ? selected : null}
          onClose={() => setDialog(null)}
          onSaved={(message) => {
            setDialog(null);
            notify(message);
            reload();
          }}
        />
      )}
    </>
  );
}

export function CustomerDialog({
  customer,
  onClose,
  onSaved,
}: {
  customer: Customer | null;
  onClose: () => void;
  onSaved: (message: string, saved: Customer) => void;
}) {
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const read = (name: string) => String(data.get(name) ?? "").trim();
    const body = { fullName: read("fullName"), phone: read("phone"), email: read("email"), address: read("address") };
    setBusy(true);
    setError("");
    setFields({});
    try {
      if (customer) {
        const saved = await customerApi.update(customer.customerId, { ...body, status: read("status") as CustomerStatus });
        onSaved("Đã cập nhật khách hàng.", saved);
      } else {
        const saved = await customerApi.create(body);
        onSaved("Đã thêm khách hàng.", saved);
      }
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal drawer title={customer ? "Sửa khách hàng" : "Thêm khách hàng"} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <Field label="Họ tên" name="fullName" defaultValue={customer?.fullName} placeholder="Nhập họ tên khách..." required error={fields.fullName} />
        <Field
          label="Số điện thoại (tùy chọn, duy nhất trong hộ)"
          name="phone"
          type="tel"
          defaultValue={customer?.phone ?? ""}
          placeholder="VD: 0901234567"
          error={fields.phone}
        />
        <Field label="Email (tùy chọn)" name="email" type="email" defaultValue={customer?.email ?? ""} placeholder="ten@example.com" error={fields.email} />
        <Field label="Địa chỉ (tùy chọn)" name="address" defaultValue={customer?.address ?? ""} placeholder="Số nhà, đường, phường..." error={fields.address} />
        {customer && (
          <label className="field">
            Trạng thái
            <select name="status" defaultValue={customer.status}>
              <option value="ACTIVE">{CUSTOMER_STATUS_LABELS.ACTIVE}</option>
              <option value="INACTIVE">{CUSTOMER_STATUS_LABELS.INACTIVE}</option>
            </select>
          </label>
        )}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Hủy
          </Button>
          <Button disabled={busy}>{busy ? "Đang lưu…" : "Lưu"}</Button>
        </div>
      </form>
    </Modal>
  );
}
