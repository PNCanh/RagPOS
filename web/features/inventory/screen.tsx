"use client";
import { useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Icon,
  Modal,
  PageHeading,
  SearchInput,
  StatCard,
} from "@/components/ui";
import { useDemo } from "@/features/demo/provider";
import { downloadExcel, formatMoney, normalizeText } from "@/lib/format";
import type { Product } from "@/types/ragpos";
export function InventoryScreen() {
  const { products, setProducts, notify, role } = useDemo();
  const [search, setSearch] = useState("");
  const [status, setStatus] = useState("all");
  const [page, setPage] = useState(1);
  const [dialog, setDialog] = useState<"add" | "edit" | "detail" | null>(null);
  const [selected, setSelected] = useState<Product | null>(null);
  const [error, setError] = useState("");
  const [exporting, setExporting] = useState(false);
  function productStatus(product: Product) {
    return product.stock - product.reserved <= 0
      ? "empty"
      : product.stock - product.reserved < product.minimum
        ? "low"
        : "available";
  }
  const matches = products.filter(
    (product) =>
      normalizeText(`${product.name} ${product.sku}`).includes(
        normalizeText(search),
      ) &&
      (status === "all" || productStatus(product) === status),
  );
  const pages = Math.max(1, Math.ceil(matches.length / 20));
  const current = Math.min(page, pages);
  const rows = matches.slice((current - 1) * 20, current * 20);
  async function exportProducts() {
    if (exporting || !matches.length) return;
    setExporting(true);
    try {
      await downloadExcel(
        "danh-sach-san-pham.xlsx",
        [
          [
            "Mã SKU",
            "Tên sản phẩm",
            "Tồn kho",
            "Đang giữ",
            "Khả dụng",
            "Giá bán",
          ],
          ...matches.map((item) => [
            item.sku,
            item.name,
            item.stock,
            item.reserved,
            item.stock - item.reserved,
            item.price,
          ]),
        ],
        { sheetName: "Danh sach san pham", moneyColumns: [5] },
      );
    } catch {
      notify("Không thể xuất file Excel. Vui lòng thử lại.");
    } finally {
      setExporting(false);
    }
  }
  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const sku = String(data.get("sku")).trim();
    if (
      products.some(
        (product) =>
          product.id !== selected?.id &&
          normalizeText(product.sku) === normalizeText(sku),
      )
    ) {
      setError("Mã SKU đã tồn tại.");
      return;
    }
    const item: Product = {
      id: selected?.id ?? `new-${products.length + 1}`,
      sku,
      name: String(data.get("name")).trim(),
      price: Number(data.get("price")),
      stock: selected?.stock ?? Number(data.get("stock")),
      reserved: selected?.reserved ?? 0,
      minimum: selected?.minimum ?? 10,
    };
    if (
      !item.name ||
      !item.sku ||
      !Number.isFinite(item.price) ||
      item.price < 0 ||
      !Number.isFinite(item.stock) ||
      item.stock < 0
    ) {
      setError("Vui lòng kiểm tra tên, mã SKU, giá và tồn kho.");
      return;
    }
    setProducts((items) =>
      selected
        ? items.map((product) => (product.id === selected.id ? item : product))
        : [...items, item],
    );
    setDialog(null);
    notify("Đã cập nhật sản phẩm trong dữ liệu mẫu.");
  }
  function open(mode: "add" | "edit" | "detail", item: Product | null = null) {
    setSelected(item);
    setError("");
    setDialog(mode);
  }
  return (
    <>
      <PageHeading
        title="Quản lý kho"
        description="Theo dõi tồn kho và trạng thái của từng sản phẩm."
        actions={
          <Button onClick={() => open("add")}>
            <Icon name="plus" size={16} />
            Thêm sản phẩm
          </Button>
        }
      />
      <div className="stat-grid">
        <StatCard
          label="Sản phẩm đang quản lý"
          value={String(products.length)}
          note="Danh mục sản phẩm hiện tại"
          icon="box"
        />
        <StatCard
          label="Số lượng đang giữ"
          value={String(products.reduce((sum, item) => sum + item.reserved, 0))}
          note="Số lượng trong đơn chưa hoàn tất"
          icon="cart"
        />
        <StatCard
          label="Cảnh báo tồn kho"
          value={String(
            products.filter((item) => productStatus(item) !== "available")
              .length,
          )}
          note="Dựa trên tồn khả dụng và ngưỡng"
          icon="bell"
        />
      </div>
      <section className="panel">
        <div className="panel-heading">
          <h2>Danh sách sản phẩm</h2>
          <span className="subtle">{matches.length} sản phẩm</span>
        </div>
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={(value) => {
              setSearch(value);
              setPage(1);
            }}
            placeholder="Tìm tên sản phẩm, mã SKU..."
          />
          <select
            aria-label="Trạng thái tồn kho"
            value={status}
            onChange={(e) => {
              setStatus(e.target.value);
              setPage(1);
            }}
          >
            <option value="all">Tất cả trạng thái</option>
            <option value="available">Còn hàng</option>
            <option value="low">Sắp hết hàng</option>
            <option value="empty">Hết hàng</option>
          </select>
          <Button
            variant="secondary"
            onClick={exportProducts}
            disabled={exporting || !matches.length}
            aria-busy={exporting}
          >
            <Icon name="download" size={16} />
            {exporting ? "Đang xuất…" : "Xuất Excel"}
          </Button>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Mã SKU</th>
                <th>Tên SP</th>
                <th>Tồn kho</th>
                <th>Đang giữ</th>
                <th>Khả dụng</th>
                <th>Trạng thái</th>
                <th>Thao tác</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((product) => (
                <tr key={product.id}>
                  <td>{product.sku}</td>
                  <td>
                    <button
                      className="text-link"
                      onClick={() => open("detail", product)}
                    >
                      {product.name}
                    </button>
                  </td>
                  <td>{product.stock}</td>
                  <td>{product.reserved}</td>
                  <td>{product.stock - product.reserved}</td>
                  <td>
                    <Badge
                      tone={
                        productStatus(product) === "empty"
                          ? "red"
                          : productStatus(product) === "low"
                            ? "amber"
                            : "green"
                      }
                    >
                      {productStatus(product) === "empty"
                        ? "Hết hàng"
                        : productStatus(product) === "low"
                          ? "Sắp hết hàng"
                          : "Còn hàng"}
                    </Badge>
                  </td>
                  <td>
                    <div className="table-actions">
                      <button onClick={() => open("detail", product)}>
                        Chi tiết
                      </button>
                      {role !== "stock" && (
                        <button onClick={() => open("edit", product)}>
                          Sửa
                        </button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!rows.length && <EmptyState />}
        <div className="pagination">
          <span>
            20 sản phẩm/trang · Hiển thị{" "}
            {matches.length ? (current - 1) * 20 + 1 : 0}–
            {Math.min(current * 20, matches.length)} trong {matches.length} sản
            phẩm
          </span>
          <div className="row">
            <Button
              variant="ghost"
              disabled={current <= 1}
              onClick={() => setPage(current - 1)}
            >
              Trước
            </Button>
            <span>
              {current} / {pages}
            </span>
            <Button
              variant="ghost"
              disabled={current >= pages}
              onClick={() => setPage(current + 1)}
            >
              Sau
            </Button>
          </div>
        </div>
      </section>
      <p className="subtle">
        Đang giữ: số lượng trong đơn chưa hoàn tất. Khả dụng = tồn kho − đang
        giữ.
      </p>
      {dialog && (
        <Modal
          drawer
          title={
            dialog === "detail"
              ? "Chi tiết sản phẩm"
              : dialog === "edit"
                ? "Sửa sản phẩm"
                : "Thêm sản phẩm"
          }
          onClose={() => setDialog(null)}
        >
          {dialog === "detail" && selected ? (
            <>
              <p className="muted">
                {selected.sku} · {selected.name}
              </p>
              <dl className="detail-grid">
                <div>
                  <dt>Mã SKU</dt>
                  <dd>{selected.sku}</dd>
                </div>
                <div>
                  <dt>Tên sản phẩm</dt>
                  <dd>{selected.name}</dd>
                </div>
                <div>
                  <dt>Số lượng tồn kho</dt>
                  <dd>{selected.stock}</dd>
                </div>
                <div>
                  <dt>Giá bán</dt>
                  <dd>{formatMoney(selected.price)}</dd>
                </div>
                <div>
                  <dt>Đang giữ</dt>
                  <dd>{selected.reserved}</dd>
                </div>
                <div>
                  <dt>Tồn khả dụng</dt>
                  <dd>{selected.stock - selected.reserved}</dd>
                </div>
              </dl>
              <h3>Lịch sử bán/nhập gần đây</h3>
              <div className="history-entry">
                <div className="row between">
                  <strong>12/10/2026 09:15</strong>
                  <Badge>Nhập hàng</Badge>
                </div>
                <p className="muted">Số lượng: +50 · Chứng từ: NH-2026-1012</p>
              </div>
              <div className="history-entry">
                <div className="row between">
                  <strong>11/10/2026 18:40</strong>
                  <Badge tone="gray">Bán hàng</Badge>
                </div>
                <p className="muted">Số lượng: −12 · Chứng từ: HD-2026-1011</p>
              </div>
              <p className="form-note">
                Lịch sử trên là ví dụ giao diện, chưa lấy từ Inventory Service.
              </p>
            </>
          ) : (
            <form className="stack" onSubmit={save}>
              <p className="muted">Nhập thông tin cơ bản cho sản phẩm.</p>
              <Field
                label="Tên sản phẩm"
                name="name"
                defaultValue={selected?.name}
                placeholder="Nhập tên sản phẩm..."
                required
              />
              <Field
                label="Mã SKU"
                name="sku"
                defaultValue={selected?.sku}
                placeholder="Nhập mã SKU..."
                required
              />
              <Field
                label="Giá bán"
                name="price"
                type="number"
                min="0"
                step="1000"
                defaultValue={selected?.price}
                placeholder="Nhập giá bán..."
                required
              />
              {!selected && (
                <Field
                  label="Tồn kho ban đầu"
                  name="stock"
                  type="number"
                  min="0"
                  step="1"
                  placeholder="Nhập số lượng..."
                  required
                />
              )}
              {error && (
                <p className="form-error" role="alert">
                  {error}
                </p>
              )}
              <div className="form-actions">
                <Button
                  type="button"
                  variant="secondary"
                  onClick={() => setDialog(null)}
                >
                  Hủy
                </Button>
                <Button>Lưu</Button>
              </div>
            </form>
          )}
        </Modal>
      )}
    </>
  );
}
