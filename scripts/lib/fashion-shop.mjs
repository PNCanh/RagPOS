// Shop data shared by scripts/seed-fashion-shop.mjs and scripts/seed-fashion-orders.mjs.

export const SHOP = {
  tenant: {
    businessName: "Thời trang An Nhiên",
    taxCode: "0318765432",
    address: "45 Lê Văn Sỹ, Phường Nhiêu Lộc, TP. Hồ Chí Minh",
  },
  owner: { fullName: "Võ Thị An Nhiên", email: "owner.annhien@example.com", phone: "0938100001", password: "Owner@12345" },
  staff: [
    { fullName: "Đỗ Minh Quân", email: "manager.quan@example.com", phone: "0938100002", role: "MANAGER", password: "Manager@12345", pin: "112233" },
    { fullName: "Ngô Thị Thu", email: "cashier.thu@example.com", phone: "0938100003", role: "SALES_STAFF", password: "Cashier@12345", pin: "223344" },
    { fullName: "Bùi Văn Khánh", email: "cashier.khanh@example.com", phone: "0938100004", role: "SALES_STAFF", password: "Cashier@12345", pin: "334455" },
    { fullName: "Huỳnh Văn Tài", email: "warehouse.tai@example.com", phone: "0938100005", role: "WAREHOUSE_STAFF", password: "Warehouse@12345", pin: "445566" },
  ],
  temporaryPassword: "Temp@12345",
};

// [sku, barcode, name, category, price, opening stock, minimum]
export const PRODUCTS = [
  ["TT-001", "8936100010012", "Áo thun cotton nam cổ tròn", "Áo", 149000, 30000, 300],
  ["TT-002", "8936100010029", "Áo thun nữ form rộng", "Áo", 139000, 30000, 300],
  ["TT-003", "8936100010036", "Áo polo nam cá sấu", "Áo", 259000, 27000, 250],
  ["TT-004", "8936100010043", "Áo sơ mi nam trắng tay dài", "Áo", 329000, 25000, 200],
  ["TT-005", "8936100010050", "Áo sơ mi nữ lụa", "Áo", 299000, 25000, 200],
  ["TT-006", "8936100010067", "Áo khoác jean unisex", "Áo", 459000, 23000, 150],
  ["TT-007", "8936100010074", "Áo hoodie nỉ unisex", "Áo", 389000, 23000, 150],
  ["TT-008", "8936100010081", "Áo len nữ cổ lọ", "Áo", 349000, 23000, 150],
  ["TT-009", "8936100010098", "Quần jean nam slim fit", "Quần", 429000, 27000, 250],
  ["TT-010", "8936100010104", "Quần jean nữ ống rộng", "Quần", 399000, 27000, 250],
  ["TT-011", "8936100010111", "Quần kaki nam", "Quần", 349000, 25000, 200],
  ["TT-012", "8936100010128", "Quần short kaki nam", "Quần", 219000, 27000, 250],
  ["TT-013", "8936100010135", "Quần tây nữ công sở", "Quần", 379000, 23000, 150],
  ["TT-014", "8936100010142", "Quần jogger thể thao", "Quần", 259000, 27000, 250],
  ["TT-015", "8936100010159", "Váy liền thân hoa nhí", "Váy đầm", 359000, 23000, 150],
  ["TT-016", "8936100010166", "Chân váy chữ A", "Váy đầm", 249000, 25000, 200],
  ["TT-017", "8936100010173", "Đầm dự tiệc dáng dài", "Váy đầm", 659000, 23000, 100],
  ["TT-018", "8936100010180", "Đồ bộ mặc nhà cotton nữ", "Đồ bộ & phụ kiện", 199000, 27000, 250],
  ["TT-019", "8936100010197", "Áo ba lỗ nam thể thao", "Áo", 99000, 30000, 300],
  ["TT-020", "8936100010203", "Quần legging nữ", "Quần", 169000, 30000, 300],
];
