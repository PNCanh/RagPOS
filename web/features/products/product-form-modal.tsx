"use client";
import { unitLabel, initialStockLabel } from "@/features/products/validation";
import { useState, type FormEvent } from "react";
import { Badge, Button, Field, Modal } from "@/components/ui";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import {
  createProduct,
  lookupProductOperation,
  retryInitialStock,
  updateProduct,
} from "@/features/products/api";
import {
  getUnitOption,
  PRODUCT_UNITS,
  validateBarcode,
  validateManualSku,
  validateProductName,
  validateQuantityByScale,
  validateSellingPriceVnd,
} from "@/features/products/validation";
import type { CategoryRecord, InitialStockStatusView, ProductView } from "@/types/product-inventory";

export function ProductFormModal({
  tenantId,
  userId,
  mode,
  product,
  categories,
  permissions,
  onClose,
  onSaved,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  mode: "create" | "edit";
  product?: ProductView;
  categories: CategoryRecord[];
  permissions: string[];
  onClose: () => void;
  onSaved: () => Promise<void> | void;
  onNotify: (message: string) => void;
}) {
  const isEdit = mode === "edit" && product != null;
  const canManage = permissions.includes("product.manage");
  const canStockIn = permissions.includes("inventory.stock_in");

  const activeCategories = categories.filter(
    (c) => c.status === "ACTIVE" || (isEdit && c.categoryId === product?.categoryId),
  );

  const [productName, setProductName] = useState(product?.productName ?? "");
  const [sku, setSku] = useState(product?.sku ?? "");
  const [barcode, setBarcode] = useState(product?.barcode ?? "");
  const [clearBarcode, setClearBarcode] = useState(false);
  const [unitCode, setUnitCode] = useState(product?.unitCode ?? "cai");
  const [sellingPrice, setSellingPrice] = useState(
    product ? String(Math.round(product.sellingPrice)) : "",
  );
  const [categoryId, setCategoryId] = useState(product?.categoryId ?? "");
  const [initialQuantity, setInitialQuantity] = useState(
    product ? String(product.initialQuantity ?? 0) : "0",
  );

  const [localFieldErrors, setLocalFieldErrors] = useState<Record<string, string>>({});
  const [localFormError, setLocalFormError] = useState("");
  const [createdProduct, setCreatedProduct] = useState<ProductView | null>(null);

  const selectedUnit = getUnitOption(unitCode) ?? PRODUCT_UNITS[0];

  const canRetryForProduct = (p: ProductView) =>
    p.initialStockIntentType === "ZERO_BALANCE_INIT" ? canManage : canStockIn;

  const formOpType = isEdit ? "UPDATE_PRODUCT" : "CREATE_PRODUCT";
  const formScope = isEdit ? `update-${product.productId}` : "create-product";

  const formSub = useOperationSubmission<ProductView>({
    tenantId,
    userId,
    operationType: formOpType,
    resourceScopeId: formScope,
    isAuthorized: canManage,
    lookupFn: lookupProductOperation,
    onSuccess: async (res) => {
      await onSaved();
      if (!isEdit && res.initialStockStatus !== "SUCCEEDED") {
        setCreatedProduct(res);
        onNotify("Đã tạo sản phẩm; bước khởi tạo tồn đầu cần kiểm tra/thử lại.");
      } else {
        onNotify(isEdit ? "Đã cập nhật thông tin sản phẩm." : `Đã tạo sản phẩm ${res.sku} thành công.`);
        onClose();
      }
    },
    onLookupSucceeded: async (lookup) => {
      onNotify(
        isEdit
          ? "Cập nhật sản phẩm trước đó đã được xác nhận hoàn tất."
          : `Sản phẩm ${lookup.resourceCode ?? ""} đã được xác nhận tạo trước đó.`,
      );
      await onSaved();
      onClose();
    },
  });

  const retrySub = useOperationSubmission<InitialStockStatusView>({
    tenantId,
    userId,
    operationType: "RETRY_INITIAL_STOCK",
    resourceScopeId: createdProduct ? `retry-init-${createdProduct.productId}` : null,
    isAuthorized: createdProduct ? canRetryForProduct(createdProduct) : false,
    lookupFn: lookupProductOperation,
    classifyResult: (statusView) =>
      statusView.status === "SUCCEEDED"
        ? "SUCCEEDED"
        : statusView.status === "FAILED"
          ? "FAILED_DEFINITIVE"
          : "INCOMPLETE_LOCKED",
    formatResultMessage: (statusView) =>
      statusView.status === "FAILED"
        ? statusView.lastError || "Khởi tạo tồn đầu thất bại dứt điểm."
        : statusView.lastError ||
          `Trạng thái khởi tạo tồn đầu hiện tại: ${initialStockLabel(statusView.status)}. Giữ nguyên khóa thao tác để thử lại hoặc đối chiếu.`,
    onSuccess: async (statusView) => {
      if (!createdProduct) return;
      if (statusView.status === "SUCCEEDED") {
        onNotify("Đã khởi tạo tồn ban đầu thành công.");
        await onSaved();
        onClose();
        return;
      }
      setCreatedProduct({
        ...createdProduct,
        initialStockStatus: statusView.status,
        inventoryVoucherId: statusView.inventoryVoucherId,
        initialStockLastError: statusView.lastError,
      });
      await onSaved();
    },
    onLookupSucceeded: async () => {
      onNotify("Khởi tạo tồn ban đầu đã được xác nhận hoàn tất.");
      await onSaved();
      onClose();
    },
  });

  function buildValidatedPayload(): {
    valid: boolean;
    createPayload?: Parameters<typeof createProduct>[0];
    updatePayload?: Parameters<typeof updateProduct>[1];
  } {
    const errs: Record<string, string> = {};
    const nameCheck = validateProductName(productName);
    if (nameCheck.error || !nameCheck.value) errs.productName = nameCheck.error!;

    const priceCheck = validateSellingPriceVnd(sellingPrice);
    if (priceCheck.error || priceCheck.value === undefined) errs.sellingPrice = priceCheck.error!;

    const barcodeCheck = clearBarcode ? { value: null } : validateBarcode(barcode);
    if (barcodeCheck.error) errs.barcode = barcodeCheck.error;

    if (!isEdit) {
      const skuCheck = validateManualSku(sku);
      if (skuCheck.error) errs.sku = skuCheck.error;

      let initQty = 0;
      if (canStockIn) {
        const qtyCheck = validateQuantityByScale(initialQuantity, selectedUnit.quantityScale, {
          allowZero: true,
          label: "Tồn kho ban đầu",
        });
        if (qtyCheck.error || qtyCheck.value == null) errs.initialQuantity = qtyCheck.error!;
        else initQty = qtyCheck.value;
      }

      if (Object.keys(errs).length > 0) {
        setLocalFieldErrors(errs);
        setLocalFormError("Vui lòng kiểm tra lại các trường bị lỗi.");
        return { valid: false };
      }

      return {
        valid: true,
        createPayload: {
          productName: nameCheck.value!,
          sku: skuCheck.value ?? null,
          barcode: barcodeCheck.value ?? null,
          unitCode: selectedUnit.code,
          sellingPrice: priceCheck.value!,
          categoryId: categoryId || null,
          initialQuantity: initQty,
        },
      };
    }

    if (Object.keys(errs).length > 0) {
      setLocalFieldErrors(errs);
      setLocalFormError("Vui lòng kiểm tra lại các trường bị lỗi.");
      return { valid: false };
    }

    const updateBody: Parameters<typeof updateProduct>[1] = {
      expectedVersion: product.version,
      productName: nameCheck.value!,
      sellingPrice: priceCheck.value!,
    };
    if (clearBarcode) {
      if (product.barcode !== null) updateBody.barcode = null;
    } else if (barcodeCheck.value !== product.barcode) {
      updateBody.barcode = barcodeCheck.value ?? null;
    }
    const nextCatId = categoryId || null;
    if (nextCatId !== product.categoryId) {
      updateBody.categoryId = nextCatId;
    }
    return { valid: true, updatePayload: updateBody };
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (formSub.isLocked || !canManage) return;

    const built = buildValidatedPayload();
    if (!built.valid) return;

    setLocalFieldErrors({});
    setLocalFormError("");

    if (!isEdit && built.createPayload) {
      await formSub.submit(
        built.createPayload,
        `Tạo ${built.createPayload.productName}`,
        (key, canonicalPayload) =>
          createProduct(canonicalPayload as Parameters<typeof createProduct>[0], key),
      );
      return;
    }

    if (isEdit && product && built.updatePayload) {
      await formSub.submit(
        built.updatePayload,
        `Cập nhật ${product.sku}`,
        (key, canonicalPayload) =>
          updateProduct(
            product.productId,
            canonicalPayload as Parameters<typeof updateProduct>[1],
            key,
          ),
      );
    }
  }

  async function handleRetryInitialStock(target: ProductView) {
    if (retrySub.isLocked || !canRetryForProduct(target)) return;
    await retrySub.submit(
      { productId: target.productId },
      `Thử lại tồn đầu ${target.sku}`,
      (key, canonicalPayload) => {
        const body = canonicalPayload as { productId: string };
        return retryInitialStock(body.productId, key);
      },
    );
  }

  const mergedFieldErrors = { ...localFieldErrors, ...formSub.fieldErrors };

  if (createdProduct) {
    return (
      <Modal title="Trạng thái khởi tạo tồn ban đầu" onClose={onClose}>
        <div className="stack">
          <div className="row between">
            <strong>
              {createdProduct.sku} · {createdProduct.productName}
            </strong>
            <Badge
              tone={
                createdProduct.initialStockStatus === "FAILED"
                  ? "red"
                  : createdProduct.initialStockStatus === "SUCCEEDED"
                    ? "green"
                    : "amber"
              }
            >
              {initialStockLabel(createdProduct.initialStockStatus)}
            </Badge>
          </div>
          <p className="muted">
            Sản phẩm đã được tạo thành công, nhưng bước ghi nhận tồn ban đầu (
            {createdProduct.initialQuantity} {unitLabel(createdProduct.unitCode)}) chưa hoàn tất ngay.
          </p>
          {createdProduct.initialStockLastError && (
            <p className="form-error" role="alert">
              {createdProduct.initialStockLastError}
            </p>
          )}

          <RecoveryBanner
            state={retrySub.state}
            storageWarning={retrySub.storageWarning}
            refreshError={retrySub.refreshError}
            busy={retrySub.isBusy}
            onCheckStatus={() => void retrySub.checkStatus()}
            onRetryUnchanged={() =>
              void retrySub.retryUncertain((key, canonicalPayload) => {
                const body = canonicalPayload as { productId: string };
                return retryInitialStock(body.productId, key);
              })
            }
            onVerifyReentered={() =>
              retrySub.verifyMissingPayload({ productId: createdProduct.productId })
            }
            onRetryRefresh={() => void onSaved()}
          />

          <div className="form-actions">
            <Button type="button" variant="secondary" onClick={onClose}>
              Đóng
            </Button>
            {canRetryForProduct(createdProduct) ? (
              createdProduct.initialStockStatus !== "SUCCEEDED" && (
                <Button
                  type="button"
                  disabled={retrySub.isLocked}
                  onClick={() => void handleRetryInitialStock(createdProduct)}
                >
                  {retrySub.isSubmitting ? "Đang thử lại..." : "Thử lại khởi tạo tồn đầu"}
                </Button>
              )
            ) : (
              <span className="subtle">
                Cần quyền{" "}
                {createdProduct.initialStockIntentType === "ZERO_BALANCE_INIT"
                  ? "product.manage"
                  : "inventory.stock_in"}{" "}
                để thử lại.
              </span>
            )}
          </div>
        </div>
      </Modal>
    );
  }

  return (
    <Modal
      title={isEdit ? `Cập nhật ${product.sku}` : "Thêm sản phẩm mới"}
      onClose={() => {
        if (
          formSub.isLocked &&
          typeof window !== "undefined" &&
          !window.confirm("Thao tác sản phẩm trước đó đang khóa chờ kiểm tra kết quả. Vẫn đóng?")
        ) {
          return;
        }
        onClose();
      }}
      wide
    >
      <form className="stack" onSubmit={handleSubmit}>
        <Field
          label="Tên sản phẩm *"
          name="productName"
          value={productName}
          disabled={!formSub.canEditInputs}
          onChange={(e) => {
            formSub.markEdited();
            setProductName(e.target.value);
          }}
          placeholder="Nhập tên sản phẩm (tối đa 200 ký tự)..."
          error={mergedFieldErrors.productName}
          required
        />

        <div className="detail-grid">
          <Field
            label={isEdit ? "Mã SKU (không thể sửa)" : "Mã SKU (để trống để tự sinh SP...)"}
            name="sku"
            value={sku}
            disabled={isEdit || !formSub.canEditInputs}
            onChange={(e) => {
              formSub.markEdited();
              setSku(e.target.value);
            }}
            placeholder="Ví dụ: SP000100"
            error={mergedFieldErrors.sku}
          />
          <div>
            <Field
              label="Mã vạch (giữ nguyên số 0 đầu)"
              name="barcode"
              value={clearBarcode ? "" : barcode}
              disabled={clearBarcode || !formSub.canEditInputs}
              onChange={(e) => {
                formSub.markEdited();
                setClearBarcode(false);
                setBarcode(e.target.value);
              }}
              placeholder="Ví dụ: 00123456"
              error={mergedFieldErrors.barcode}
            />
            {isEdit && product.barcode && (
              <label className="row" style={{ marginTop: 6, gap: 6, fontSize: 12 }}>
                <input
                  type="checkbox"
                  checked={clearBarcode}
                  disabled={!formSub.canEditInputs}
                  onChange={(e) => {
                    formSub.markEdited();
                    setClearBarcode(e.target.checked);
                  }}
                />
                Xóa mã vạch hiện tại
              </label>
            )}
          </div>
        </div>

        <div className="detail-grid">
          <div className="field">
            <label htmlFor="prod-unit">
              Đơn vị tính {isEdit ? "(cố định)" : "*"}
            </label>
            <select
              id="prod-unit"
              value={unitCode}
              disabled={isEdit || !formSub.canEditInputs}
              onChange={(e) => {
                formSub.markEdited();
                setUnitCode(e.target.value);
              }}
            >
              {PRODUCT_UNITS.map((u) => (
                <option key={u.code} value={u.code}>
                  {u.label} ({u.quantityScale === 0 ? "số nguyên" : "tối đa 3 số lẻ"})
                </option>
              ))}
            </select>
            {mergedFieldErrors.unitCode && (
              <span className="field-error">{mergedFieldErrors.unitCode}</span>
            )}
          </div>

          <div className="field">
            <label htmlFor="prod-cat">Danh mục</label>
            <select
              id="prod-cat"
              value={categoryId}
              disabled={!formSub.canEditInputs}
              onChange={(e) => {
                formSub.markEdited();
                setCategoryId(e.target.value);
              }}
            >
              <option value="">-- Không thuộc danh mục --</option>
              {activeCategories.map((c) => (
                <option key={c.categoryId} value={c.categoryId}>
                  {c.categoryName}
                  {c.status === "INACTIVE" ? " (Ngừng dùng)" : ""}
                </option>
              ))}
            </select>
          </div>
        </div>

        <div className="detail-grid">
          <Field
            label="Giá bán (VND nguyên) *"
            name="sellingPrice"
            type="text"
            inputMode="numeric"
            value={sellingPrice}
            disabled={!formSub.canEditInputs}
            onChange={(e) => {
              formSub.markEdited();
              setSellingPrice(e.target.value);
            }}
            placeholder="Ví dụ: 15000"
            error={mergedFieldErrors.sellingPrice}
            required
          />
          {!isEdit ? (
            canStockIn ? (
              <Field
                label={`Số lượng tồn ban đầu (${selectedUnit.label}) *`}
                name="initialQuantity"
                type="text"
                inputMode="decimal"
                value={initialQuantity}
                disabled={!formSub.canEditInputs}
                onChange={(e) => {
                  formSub.markEdited();
                  setInitialQuantity(e.target.value);
                }}
                placeholder={selectedUnit.quantityScale === 0 ? "0" : "0.000"}
                error={mergedFieldErrors.initialQuantity}
                required
              />
            ) : (
              <div className="field">
                <label>Tồn kho ban đầu</label>
                <input value="0 (tự động)" disabled />
                <span className="subtle">
                  Bạn chưa có quyền inventory.stock_in nên chỉ khởi tạo với tồn 0.
                </span>
              </div>
            )
          ) : (
            <div className="field">
              <label>Phiên bản hiện tại</label>
              <input value={`v${product.version}`} disabled />
            </div>
          )}
        </div>

        <RecoveryBanner
          state={formSub.state}
          formError={localFormError}
          storageWarning={formSub.storageWarning}
          refreshError={formSub.refreshError}
          busy={formSub.isBusy}
          onCheckStatus={() => void formSub.checkStatus()}
          onRetryUnchanged={() =>
            void formSub.retryUncertain((key, canonicalPayload) =>
              isEdit && product
                ? updateProduct(
                    product.productId,
                    canonicalPayload as Parameters<typeof updateProduct>[1],
                    key,
                  )
                : createProduct(canonicalPayload as Parameters<typeof createProduct>[0], key),
            )
          }
          onVerifyReentered={() => {
            const built = buildValidatedPayload();
            if (built.valid) {
              formSub.verifyMissingPayload(
                isEdit ? built.updatePayload : built.createPayload,
              );
            }
          }}
          onRetryRefresh={() => void onSaved()}
        />

        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            {formSub.isLocked ? "Đóng (giữ trạng thái khóa)" : "Hủy"}
          </Button>
          <Button type="submit" disabled={formSub.isLocked || !canManage}>
            {formSub.isSubmitting ? "Đang lưu..." : isEdit ? "Lưu thay đổi" : "Tạo sản phẩm"}
          </Button>
        </div>
      </form>
    </Modal>
  );
}
