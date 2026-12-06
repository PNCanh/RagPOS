# Law Chat Page Overrides

> **PROJECT:** RagPOS
> **Generated:** 2026-12-01 22:45:32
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

- Avoid: Send or clear text on every Enter keydown or submit from compositionend

---

## Page-Specific Components

- No unique components for this page

---

## Recommendations

- Effects: Hover tooltips, chart zoom on click, row highlighting on hover, smooth filter animations, data loading spinners
- Forms: Cancel the default action of handled Enter before guarding isComposing or legacy keyCode 229; preserve Shift+Enter and modifier policy; ignore repeats; retain a submit button for virtual keyboards

---

## RagPOS: màn Tra cứu luật (`/law`)

- **Bong bóng chat:** người dùng = `--color-primary` chữ `--color-on-primary`; trợ lý = `--color-muted` viền `--color-border`; bo `--radius-lg`; tối đa 80% chiều rộng (95% trên mobile).
- **Nguồn trích dẫn:** hiển thị dạng link đậm có icon, luôn kèm chữ (không chỉ màu).
- **Ô nhập:** cao 44px, nút gửi là icon-button 44px có `aria-label="Gửi"`; Enter gửi nhưng bỏ qua khi IME đang gõ (`isComposing`).
- **Trạng thái chờ:** dùng `Skeleton` cho câu trả lời đang tải, không dùng spinner toàn màn.
- **Gợi ý câu hỏi:** chip bo tròn `--radius-full`, min-height 36px, chữ `--text-sm`.
