"use client";
import { useEffect, useState } from "react";
import { Button, EmptyState, Modal, SearchInput } from "@/components/ui";
import { useSession } from "@/features/session/provider";
import type { Customer } from "@/types/customer";
import { customerApi } from "./api";
import { CustomerDialog } from "./screen";

/**
 * FR-POS05: the customer block of the order summary. Shows the attached customer by name, lets the cashier pick one
 * from a quick search (and, with customer.manage, add a new one on the spot) or detach it for a walk-in sale.
 */
export function CustomerSelect({
  customerId,
  editable,
  busy,
  onChange,
}: {
  customerId: string | null;
  editable: boolean;
  busy: boolean;
  onChange: (customerId: string | null) => Promise<boolean>;
}) {
  const [loaded, setLoaded] = useState<Customer | null>(null);
  const [picker, setPicker] = useState(false);
  // The last profile fetched or picked; only shown while it is the one attached to the order.
  const customer = customerId && loaded?.customerId === customerId ? loaded : null;

  useEffect(() => {
    if (!customerId || loaded?.customerId === customerId) return;
    let cancelled = false;
    customerApi
      .get(customerId)
      .then((found) => {
        if (!cancelled) setLoaded(found);
      })
      .catch(() => {
        /* the order still shows the short id */
      });
    return () => {
      cancelled = true;
    };
  }, [customerId, loaded]);

  return (
    <div className="stack">
      <div className="row between">
        <span>
          <span className="muted">Khách hàng: </span>
          {customerId ? (
            <strong>
              {customer ? customer.fullName : customerId.slice(0, 8).toUpperCase()}
              {customer?.phone && <span className="subtle"> · {customer.phone}</span>}
            </strong>
          ) : (
            <strong>Khách vãng lai</strong>
          )}
        </span>
        {editable && (
          <span className="row">
            <Button type="button" variant="secondary" disabled={busy} onClick={() => setPicker(true)}>
              {customerId ? "Đổi khách" : "Chọn khách"}
            </Button>
            {customerId && (
              <button className="text-link" type="button" disabled={busy} onClick={() => onChange(null)}>
                Bỏ gắn
              </button>
            )}
          </span>
        )}
      </div>
      {picker && (
        <CustomerPicker
          busy={busy}
          onPick={(picked) => {
            setLoaded(picked);
            onChange(picked.customerId).then((ok) => {
              if (ok) setPicker(false);
            });
          }}
          onClose={() => setPicker(false)}
        />
      )}
    </div>
  );
}

/** Quick search by name or phone over the tenant's active customers, with an inline "add" for those allowed to. */
export function CustomerPicker({ onPick, onClose, busy }: { onPick: (customer: Customer) => void; onClose: () => void; busy: boolean }) {
  const { hasPermission } = useSession();
  const canCreate = hasPermission("customer.manage");
  const [search, setSearch] = useState("");
  const [results, setResults] = useState<Customer[]>([]);
  const [loading, setLoading] = useState(true);
  const [creating, setCreating] = useState(false);

  useEffect(() => {
    let cancelled = false;
    const handle = setTimeout(() => {
      customerApi
        .search({ q: search.trim() || undefined, status: "ACTIVE", size: 30 })
        .then((page) => {
          if (!cancelled) setResults(page.items);
        })
        .catch(() => {
          if (!cancelled) setResults([]);
        })
        .finally(() => {
          if (!cancelled) setLoading(false);
        });
    }, 250);
    return () => {
      cancelled = true;
      clearTimeout(handle);
    };
  }, [search]);

  if (creating) {
    return (
      <CustomerDialog
        customer={null}
        onClose={() => setCreating(false)}
        onSaved={(_message, saved) => {
          setCreating(false);
          onPick(saved);
        }}
      />
    );
  }

  return (
    <Modal title="Chọn khách hàng" onClose={onClose}>
      <div className="row">
        <SearchInput placeholder="Tìm theo tên hoặc số điện thoại" value={search} onChange={setSearch} />
        {canCreate && (
          <Button type="button" variant="secondary" disabled={busy} onClick={() => setCreating(true)}>
            Thêm khách mới
          </Button>
        )}
      </div>
      <div className="product-picker-list">
        {results.map((customer) => (
          <button key={customer.customerId} type="button" disabled={busy} onClick={() => onPick(customer)}>
            <span>
              <strong>{customer.fullName}</strong>
              <small className="muted" style={{ display: "block" }}>
                {customer.phone ?? "Không có số điện thoại"}
                {customer.email ? ` · ${customer.email}` : ""}
              </small>
            </span>
          </button>
        ))}
        {!loading && !results.length && (
          <EmptyState text={canCreate ? "Không tìm thấy khách hàng. Bấm “Thêm khách mới” để tạo hồ sơ." : "Không tìm thấy khách hàng đang giao dịch."} />
        )}
      </div>
    </Modal>
  );
}
