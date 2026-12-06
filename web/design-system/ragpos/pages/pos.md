# Pos Page Overrides

> **PROJECT:** RagPOS
> **Generated:** 2026-12-01 22:45:31
> **Page Type:** Dashboard / Data View

> ⚠️ **IMPORTANT:** Rules in this file **override** the Master file (`design-system/MASTER.md`).
> Only deviations from the Master are documented here. For all other rules, refer to the Master.

---

## Page-Specific Rules

### Layout Overrides

- **Max Width:** 1400px or full-width
- **Grid:** 12-column grid for data flexibility

### Spacing Overrides

- **Content Density:** High — optimize for information display

### Typography Overrides

- No overrides — use Master typography

### Color Overrides

- No overrides — use Master colors

### Component Overrides

- No overrides — use Master component specs

---

## Page-Specific Components

- No unique components for this page

---

## Recommendations

- Effects: Hover tooltips, chart zoom on click, row highlighting on hover, smooth filter animations, data loading spinners

---

## RagPOS: màn Bán hàng (`/sales`, `/pin`, thanh toán)

- **Touch target:** mọi nút/ô bấm ở quầy ≥ 44×44px, khoảng cách ≥ 8px (`.sales-layout .icon-button`, `.quantity-control button`, `.order-tab`, `.numpad button` ≥ 52px).
- **Mật độ cao:** padding dòng sản phẩm `--space-md`, bảng dùng `--space-sm`/`--space-md`; không giảm cỡ chữ dưới 13px.
- **Số liệu:** giá, tạm tính, tổng dùng `tabular-nums`; tổng tiền cỡ `--text-xl`, đậm 600.
- **Nút thanh toán:** primary, full width, cao 48px (`.button-full`).
- **Numpad (PIN, nhập tiền mặt):** component `Numpad` trong `components/ui.tsx`; phím nền `--color-muted`, chữ `--text-2xl`, phím xóa dùng icon SVG kèm `aria-label`.
- **Phản hồi:** nút bị vô hiệu khi đang gửi (opacity 0.5 + cursor not-allowed); hoàn tất → toast `role="status"`.
