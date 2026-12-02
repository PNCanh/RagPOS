"use client";
import { useEffect, useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Icon,
  Modal,
  PageHeading,
  SearchInput,
} from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { errorMessage, fieldErrors } from "@/lib/api";
import { formatMoney, formatNumber } from "@/lib/format";
import type { Category, Product, ProductStatus } from "@/types/product";
import { productApi } from "./api";

const PAGE_SIZE = 20;

export function ProductsScreen() {
  const { notify, hasPermission } = useSession();
  const canManage = hasPermission("product.manage");
  const [search, setSearch] = useState("");
  const [debounced, setDebounced] = useState("");
  const [status, setStatus] = useState<ProductStatus | "">("");
  const [categoryId, setCategoryId] = useState("");
  const [page, setPage] = useState(0);
  const [rows, setRows] = useState<Product[]>([]);
  const [total, setTotal] = useState(0);
  const [categories, setCategories] = useState<Category[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [reloadKey, setReloadKey] = useState(0);
  const [dialog, setDialog] = useState<"create" | "edit" | "categories" | null>(null);
  const [selected, setSelected] = useState<Product | null>(null);

  useEffect(() => {
    const timer = setTimeout(() => setDebounced(search.trim()), 300);
    return () => clearTimeout(timer);
  }, [search]);

  useEffect(() => {
    let cancelled = false;
    productApi
      .categories()
      .then((list) => {
        if (!cancelled) setCategories(list);
      })
      .catch(() => {
        /* categories are optional for listing */
      });
    return () => {
      cancelled = true;
    };
  }, [reloadKey]);

  useEffect(() => {
    let cancelled = false;
    productApi
      .search({ q: debounced, status, categoryId, page, size: PAGE_SIZE })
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
  }, [debounced, status, categoryId, page, reloadKey]);

  function reload() {
    setLoading(true);
    setError("");
    setReloadKey((key) => key + 1);
  }

  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));

  return (
    <>
      <PageHeading
        title="Sản phẩm"
        description="Danh mục và thông tin sản phẩm của hộ kinh doanh. Tồn kho được theo dõi ở mục Kho."
        actions={
          canManage ? (
            <>
              <Button variant="secondary" onClick={() => setDialog("categories")}>
                Danh mục
              </Button>
              <Button
                onClick={() => {
                  setSelected(null);
                  setDialog("create");
                }}
              >
                <Icon name="plus" size={16} />
                Thêm sản phẩm
              </Button>
            </>
          ) : undefined
        }
      />
      <section className="panel">
        <div className="panel-heading">
          <h2>Danh sách sản phẩm</h2>
          <span className="subtle">{formatNumber(total)} sản phẩm</span>
        </div>
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={(value) => {
              setSearch(value);
              setPage(0);
            }}
            placeholder="Tìm theo tên, SKU hoặc barcode..."
          />
          <select
            aria-label="Danh mục"
            value={categoryId}
            onChange={(e) => {
              setCategoryId(e.target.value);
              setPage(0);
            }}
          >
            <option value="">Mọi danh mục</option>
            {categories.map((category) => (
              <option key={category.categoryId} value={category.categoryId}>
                {category.categoryName}
              </option>
            ))}
          </select>
          <select
            aria-label="Trạng thái kinh doanh"
            value={status}
            onChange={(e) => {
              setStatus(e.target.value as ProductStatus | "");
              setPage(0);
            }}
          >
            <option value="">Tất cả trạng thái</option>
            <option value="ACTIVE">Đang bán</option>
            <option value="DISCONTINUED">Ngừng kinh doanh</option>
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
                <th>SKU</th>
                <th>Tên sản phẩm</th>
                <th>Barcode</th>
                <th>Danh mục</th>
                <th>Đơn vị</th>
                <th>Giá bán</th>
                <th>Trạng thái</th>
                {canManage && <th>Thao tác</th>}
              </tr>
            </thead>
            <tbody>
              {rows.map((product) => (
                <tr key={product.productId}>
                  <td>{product.sku}</td>
                  <td>
                    <strong>{product.productName}</strong>
                  </td>
                  <td>{product.barcode ?? "—"}</td>
                  <td>{product.categoryName ?? <span className="muted">Chưa phân loại</span>}</td>
                  <td>{product.unitCode}</td>
                  <td>{formatMoney(product.sellingPrice)}</td>
                  <td>
                    <Badge tone={product.status === "ACTIVE" ? "green" : "gray"}>
                      {product.status === "ACTIVE" ? "Đang bán" : "Ngừng kinh doanh"}
                    </Badge>
                  </td>
                  {canManage && (
                    <td>
                      <div className="table-actions">
                        <button
                          onClick={() => {
                            setSelected(product);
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
        {!loading && !rows.length && <EmptyState text="Chưa có sản phẩm nào khớp bộ lọc." />}
        <div className="pagination">
          <span>
            {PAGE_SIZE} sản phẩm/trang · Trang {page + 1} / {pages}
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
      {(dialog === "create" || dialog === "edit") && (
        <ProductDialog
          product={dialog === "edit" ? selected : null}
          categories={categories.filter((c) => c.status === "ACTIVE")}
          onClose={() => setDialog(null)}
          onSaved={(message) => {
            setDialog(null);
            notify(message);
            reload();
          }}
        />
      )}
      {dialog === "categories" && (
        <CategoriesDialog
          categories={categories}
          onClose={() => setDialog(null)}
          onChanged={() => {
            setReloadKey((key) => key + 1);
          }}
        />
      )}
    </>
  );
}

function ProductDialog({
  product,
  categories,
  onClose,
  onSaved,
}: {
  product: Product | null;
  categories: Category[];
  onClose: () => void;
  onSaved: (message: string) => void;
}) {
  const [error, setError] = useState("");
  const [fields, setFields] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const read = (name: string) => String(data.get(name) ?? "").trim();
    setBusy(true);
    setError("");
    setFields({});
    try {
      if (product) {
        await productApi.update(product.productId, {
          productName: read("productName"),
          barcode: read("barcode"),
          categoryId: read("categoryId") || null,
          sellingPrice: Number(read("sellingPrice")),
          status: read("status") as ProductStatus,
        });
        onSaved("Đã cập nhật sản phẩm.");
      } else {
        await productApi.create({
          sku: read("sku"),
          barcode: read("barcode") || undefined,
          productName: read("productName"),
          categoryId: read("categoryId") || null,
          unitCode: read("unitCode"),
          quantityScale: Number(read("quantityScale")),
          sellingPrice: Number(read("sellingPrice")),
        });
        onSaved("Đã tạo sản phẩm và khởi tạo tồn kho bằng 0.");
      }
    } catch (err) {
      setError(errorMessage(err));
      setFields(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal drawer title={product ? "Sửa sản phẩm" : "Thêm sản phẩm"} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        {!product && (
          <Field label="Mã SKU" name="sku" placeholder="VD: SKU-001" required error={fields.sku} />
        )}
        <Field
          label="Tên sản phẩm"
          name="productName"
          defaultValue={product?.productName}
          placeholder="Nhập tên sản phẩm..."
          required
          error={fields.productName}
        />
        <Field
          label="Barcode (tùy chọn)"
          name="barcode"
          defaultValue={product?.barcode ?? ""}
          placeholder="Quét hoặc nhập mã vạch"
          error={fields.barcode}
        />
        <label className="field">
          Danh mục
          <select name="categoryId" defaultValue={product?.categoryId ?? ""}>
            <option value="">Chưa phân loại</option>
            {categories.map((category) => (
              <option key={category.categoryId} value={category.categoryId}>
                {category.categoryName}
              </option>
            ))}
          </select>
        </label>
        {product ? (
          <p className="subtle">
            Đơn vị tính: <strong>{product.unitCode}</strong> · độ chính xác {product.quantityScale} chữ số thập phân (không đổi sau khi tạo).
          </p>
        ) : (
          <div className="form-grid">
            <Field label="Đơn vị tính" name="unitCode" placeholder="cái, kg, lít..." required error={fields.unitCode} />
            <label className="field">
              Số thập phân của số lượng
              <select name="quantityScale" defaultValue="0">
                <option value="0">0 (đếm nguyên)</option>
                <option value="1">1</option>
                <option value="2">2</option>
                <option value="3">3 (cân, lít)</option>
              </select>
            </label>
          </div>
        )}
        <Field
          label="Giá bán (VND)"
          name="sellingPrice"
          type="number"
          min="0"
          step="100"
          defaultValue={product?.sellingPrice}
          required
          error={fields.sellingPrice}
        />
        {product && (
          <label className="field">
            Trạng thái kinh doanh
            <select name="status" defaultValue={product.status}>
              <option value="ACTIVE">Đang bán</option>
              <option value="DISCONTINUED">Ngừng kinh doanh</option>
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

function CategoriesDialog({
  categories,
  onClose,
  onChanged,
}: {
  categories: Category[];
  onClose: () => void;
  onChanged: () => void;
}) {
  const [name, setName] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  async function add(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError("");
    try {
      await productApi.createCategory(name);
      setName("");
      onChanged();
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  async function toggle(category: Category) {
    setError("");
    try {
      await productApi.updateCategory(category.categoryId, {
        status: category.status === "ACTIVE" ? "INACTIVE" : "ACTIVE",
      });
      onChanged();
    } catch (err) {
      setError(errorMessage(err));
    }
  }

  return (
    <Modal title="Danh mục sản phẩm" onClose={onClose}>
      <form className="row" onSubmit={add}>
        <Field label="Tên danh mục mới" value={name} onChange={(e) => setName(e.target.value)} required />
        <Button disabled={busy || !name.trim()}>Thêm</Button>
      </form>
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      {!categories.length && <p className="muted">Chưa có danh mục nào.</p>}
      <ul className="stack">
        {categories.map((category) => (
          <li key={category.categoryId} className="row between">
            <span>
              {category.categoryName}{" "}
              <Badge tone={category.status === "ACTIVE" ? "green" : "gray"}>
                {category.status === "ACTIVE" ? "Đang dùng" : "Ngừng"}
              </Badge>
            </span>
            <Button variant="ghost" onClick={() => toggle(category)}>
              {category.status === "ACTIVE" ? "Ngừng dùng" : "Bật lại"}
            </Button>
          </li>
        ))}
      </ul>
    </Modal>
  );
}
