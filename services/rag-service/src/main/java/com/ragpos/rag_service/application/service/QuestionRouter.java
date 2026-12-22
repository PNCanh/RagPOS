package com.ragpos.rag_service.application.service;

import com.ragpos.rag_service.domain.model.VietnameseText;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides, without any language model, which data a question needs: the store tools (revenue, top_products, orders,
 * product_stock, staff, catalog) with their dates, product, filters and status, or else a search of the uploaded
 * documents.
 * <ul>
 * <li>Intent: Vietnamese keywords, accent-insensitive ("doanh thu", "đơn hàng", "tồn kho"...). A question with legal
 * vocabulary and no date ("doanh thu bao nhiêu thì phải nộp thuế?") is a document question, not a sales one.</li>
 * <li>Dates: dd/mm/yyyy (mm/dd/yyyy when the second number cannot be a month), yyyy-mm-dd, "ngày 5 tháng 3 năm 2026",
 * dd/mm, "tháng 11/2026", hôm nay, hôm qua, hôm kia, tuần này/trước, tháng này/trước, năm nay/ngoái, "7 ngày qua",
 * "từ ... đến ...". Up to two periods ("tháng trước so với tháng này") give one action each.</li>
 * <li>Product: quoted text, or the words after "sản phẩm", "mặt hàng", "giá (của)" or "tồn/nhập/xuất kho (của)".</li>
 * <li>Staff: accounts, roles and permissions ("có bao nhiêu nhân viên", "quyền của Lan").</li>
 * <li>Catalogue: products with price, stock and category filters ("sản phẩm giá dưới 20k", "mặt hàng nào sắp hết",
 * "giá của Bánh ABC"). Stock movements ("nhập xuất kho của ABC") read the stock history instead.</li>
 * </ul>
 */
@Component
public class QuestionRouter {

    /** tool: revenue, top_products, orders, product_stock, staff, catalog or documents; args as the tools read them. */
    public record Action(String tool, ObjectNode args) {
    }

    public record DateRange(LocalDate from, LocalDate to) {
    }

    /** {@code legal}: the question uses legal vocabulary, so legal documents are searched first. */
    public record Route(List<Action> actions, List<DateRange> dates, boolean legal) {

        public boolean hasSalesData() {
            return actions.stream().anyMatch(a -> !"documents".equals(a.tool()));
        }
    }

    private static final int MAX_PERIODS = 2;

    private static final List<String> REVENUE = List.of("doanh thu", "thu nhap", "doanh so", "tien ban", "ban duoc bao nhieu",
            "thu duoc bao nhieu", "tong tien ban", "tien thu duoc", "kiem duoc");
    private static final List<String> TOP_PRODUCTS = List.of("ban chay", "ban nhieu nhat", "ban it nhat", "san pham nao ban",
            "mat hang nao ban", "top san pham", "ban duoc nhieu");
    private static final List<String> ORDERS = List.of("don hang", "bao nhieu don", "don gan nhat", "don moi nhat", "don cuoi",
            "don nao", "so don", "don bi huy", "don da huy", "don cho thanh toan");
    private static final List<String> LATEST = List.of("gan nhat", "moi nhat", "cuoi cung", "vua roi", "gan day nhat", "vua tao");
    private static final List<String> STOCK = List.of("ton kho", "nhap kho", "xuat kho", "xuat nhap", "nhap xuat", "con bao nhieu",
            "con hang", "het hang", "so luong ton", "trong kho");
    /** Stock questions about movements read the history (product_stock); the others the catalogue with its stock. */
    private static final List<String> MOVEMENT = List.of(" nhap kho ", " xuat kho ", " xuat nhap ", " nhap xuat ", " lich su ",
            " bien dong ", " nhap hang ", " xuat hang ", " phieu nhap ", " phieu xuat ");

    // Matched on the question folded to plain words between spaces.
    private static final List<String> STAFF_NOUNS = List.of(" nhan vien ", " nhan su ", " tai khoan ", " thu ngan ", " quan ly ",
            " nguoi dung ", " thu kho ");
    private static final List<String> STAFF_ASKS = List.of(" bao nhieu ", " danh sach ", " liet ke ", " nhung ai ", " ai ", " gom ",
            " quyen ", " vai tro ", " thong tin ", " email ", " so dien thoai ", " sdt ", " trang thai ", " bi khoa ", " dang nhap ",
            " hien co ", " co may ", " tat ca ");
    private static final List<String> PRODUCT_NOUNS = List.of(" san pham ", " mat hang ", " hang hoa ", " danh muc ", " mon ");
    private static final List<String> PRODUCT_ASKS = List.of(" bao nhieu ", " danh sach ", " liet ke ", " tat ca ", " thong tin ",
            " gia ", " ton ", " con hang ", " ma vach ", " sku ", " tim ", " co nhung ", " gom nhung ", " san pham nao ",
            " mat hang nao ", " hang nao ", " loai nao ", " mon nao ");
    private static final List<String> PRICE_WORDS = List.of(" gia ban ", " bang gia ", " gia cua ", " gia bao nhieu ", " re nhat ",
            " dat nhat ", " gia cao nhat ", " gia thap nhat ");
    private static final List<String> OUT_OF_STOCK = List.of(" het hang ", " da het ", " khong con hang ");
    private static final List<String> LOW_STOCK = List.of(" sap het ", " duoi muc toi thieu ", " duoi nguong ", " can nhap them ",
            " can nhap ", " ton thap ");
    private static final String UNIT = "(k|nghin|ngan|trieu|tr|d|dong|vnd)";
    private static final String BELOW = "duoi|nho hon|it hon|thap hon|khong qua|khong vuot qua|toi da|<=|<";
    private static final String ABOVE = "tren|lon hon|cao hon|nhieu hon|it nhat|toi thieu|>=|>";
    private static final Pattern PRICE = Pattern.compile("\\bgia(?: ban)?(?: (?:la|o muc|cua san pham))? ?(" + BELOW + "|" + ABOVE
            + "|tu)? ?(\\d[\\d.,]*) ?" + UNIT + "?\\b(?: ?(?:den|toi|-) ?(\\d[\\d.,]*) ?" + UNIT + "?\\b)?");
    private static final Pattern PRICE_BARE = Pattern.compile("\\b(" + BELOW + "|" + ABOVE + "|tu) ?(\\d[\\d.,]*) ?" + UNIT
            + "\\b(?: ?(?:den|toi|-) ?(\\d[\\d.,]*) ?" + UNIT + "?\\b)?");
    private static final Pattern STOCK_LIMIT = Pattern.compile("\\b(?:ton(?: kho)?|so luong(?: ton)?|con lai|con) ?(" + BELOW + "|"
            + ABOVE + ") ?(\\d+)");
    private static final List<String> LEGAL = List.of("thue", "le phi", "mon bai", "luat", "nghi dinh", "thong tu", "nghi quyet",
            "quy dinh", "phap luat", "phap ly", "nghia vu", "xu phat", "vi pham", "giay phep", "dang ky kinh doanh", "ke khai",
            "to khai", "gtgt", "tncn", "bao hiem xa hoi", "hop dong lao dong", "luong toi thieu", "hoa don dien tu", "che do ke toan");

    private static final Pattern RANGE = Pattern.compile("\\btu (?:ngay )?(.+?) (?:den|toi) (?:het )?(?:ngay )?(.+?)(?=$|[?,.!]| (?:la|thi|co|duoc|ban|bao)\\b)");
    private static final Pattern DMY = Pattern.compile("(?<![\\d/.-])(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4})(?![\\d/])");
    private static final Pattern ISO = Pattern.compile("(?<![\\d/-])(\\d{4})-(\\d{1,2})-(\\d{1,2})(?![\\d-])");
    private static final Pattern WORDS = Pattern.compile("\\bngay (\\d{1,2}) thang (\\d{1,2})(?: nam (\\d{4}))?");
    private static final Pattern MONTH = Pattern.compile("\\bthang (\\d{1,2})(?:(?:/| nam )(\\d{4}))?(?![\\d/])");
    private static final Pattern DM = Pattern.compile("(?<![\\d/.-])(\\d{1,2})/(\\d{1,2})(?![\\d/])");
    private static final Pattern LAST_DAYS = Pattern.compile("\\b(\\d{1,3}) ngay (?:qua|gan day|gan nhat|vua qua|truoc)");
    private static final Pattern RELATIVE = Pattern.compile(
            "\\b(hom nay|bay gio|hom qua|hom kia|tuan nay|tuan truoc|tuan roi|thang nay|thang truoc|thang roi|nam nay|nam ngoai|nam truoc)\\b");

    private static final String STOP = "trong|từ|tháng|tuần|hôm|ngày|năm|là|thế|như|còn|bao|có|đã|gần|hiện|nhập|xuất|tồn|ra|vào|bán"
            + "|thì|của|đến|so|và|với|nào|sao|bây|hết|giờ|ở|tại|giá|dưới|trên|nhỏ|lớn|cao|thấp|không|tối|hơn|đang|nhất|rẻ|đắt|mấy"
            + "|sắp|ít|nhiều|bị|loại|danh";
    private static final Pattern CATEGORY = Pattern.compile(
            "(?iU)danh mục\\s+(?!(?:" + STOP + ")\\b)([\\p{L}\\p{N}][\\p{L}\\p{N} .\\-_/]*?)(?=\\s+(?:" + STOP + ")\\b|\\s*[?.,!]|\\s*$)");
    private static final Pattern STAFF_NAME = Pattern.compile(
            "(?iU)(?:quyền(?: hạn)?(?: cụ thể)?|thông tin|tài khoản|vai trò)\\s+của\\s+(?:nhân viên|anh|chị|bạn|quản lý|thu ngân)?\\s*"
                    + "([\\p{L}][\\p{L} ]*?)(?=\\s*[?.,!]|\\s*$|\\s+(?:là|có|được|thế|như|gồm|bao)\\b)");
    private static final Pattern NUMBER_ONLY = Pattern.compile("(?iU)[\\d.,]+\\s*(k|nghìn|ngàn|triệu|tr|đ|đồng|vnd)?");

    private static final Pattern QUOTED = Pattern.compile("[\"“”']([^\"“”']{1,80})[\"“”']");
    private static final Pattern PRODUCT = Pattern.compile(
            "(?iU)(?:sản phẩm|mặt hàng|giá(?: bán)?(?: của)?(?: sản phẩm| mặt hàng)?|(?:tồn|nhập|xuất|xuất nhập|nhập xuất) kho(?: của)?(?: sản phẩm| mặt hàng)?)\\s+(?:mã\\s+)?"
                    + "(?!(?:" + STOP + ")\\b)([\\p{L}\\p{N}][\\p{L}\\p{N} .\\-_/]*?)(?=\\s+(?:" + STOP + ")\\b|\\s*[?.,!]|\\s*$)");

    private final ObjectMapper json;
    private final Clock clock;

    public QuestionRouter(ObjectMapper json, Clock clock) {
        this.json = json;
        this.clock = clock;
    }

    public Route route(String question) {
        return route(question, null);
    }

    /** The subject of {@code previous} for the periods of a follow-up that names only a period ("còn hôm qua?"). */
    public Route followUp(String previous, List<DateRange> dates) {
        return route(previous, dates);
    }

    private Route route(String question, List<DateRange> periodsOverride) {
        String folded = " " + VietnameseText.fold(question).replaceAll("\\s+", " ").trim() + " ";
        List<DateRange> dates = periodsOverride == null ? dates(folded) : periodsOverride;
        boolean legal = containsAny(folded, LEGAL);
        // "Doanh thu bao nhiêu thì phải nộp thuế?" asks about the law; with a date it asks about the store's figures.
        boolean salesAllowed = !legal || !dates.isEmpty();

        String words = " " + folded.replaceAll("[^a-z0-9]+", " ").trim() + " ";
        List<Action> actions = new ArrayList<>();
        if (salesAllowed) {
            if (isStaffQuestion(question, words)) actions.add(new Action("staff", staffArgs(question, words)));
            boolean topProducts = containsAny(folded, TOP_PRODUCTS);
            boolean revenue = !topProducts && containsAny(folded, REVENUE);
            boolean orders = containsAny(folded, ORDERS);
            boolean stock = containsAny(folded, STOCK);
            List<DateRange> periods = dates.isEmpty() ? List.of() : dates.subList(0, Math.min(MAX_PERIODS, dates.size()));
            if (revenue) addPerPeriod(actions, "revenue", periods, null);
            if (topProducts) {
                ObjectNode extra = json.createObjectNode().put("sort", folded.contains("doanh thu") ? "revenue" : "quantity");
                addPerPeriod(actions, "top_products", periods, extra);
            }
            if (orders) {
                ObjectNode extra = json.createObjectNode();
                String status = orderStatus(folded);
                if (status != null) extra.put("status", status);
                if (periods.isEmpty() && containsAny(folded, LATEST)) {
                    actions.add(new Action("orders", extra));
                } else {
                    addPerPeriod(actions, "orders", periods, extra);
                }
            }
            boolean movement = stock && containsAny(words, MOVEMENT);
            ObjectNode catalog = topProducts || movement ? null : catalogArgs(question, folded, words, stock, revenue || orders);
            if (catalog != null) actions.add(new Action("catalog", catalog));
            if (movement) {
                ObjectNode args = json.createObjectNode();
                String product = product(question);
                if (product != null) args.put("product", product);
                if (!periods.isEmpty()) {
                    args.put("from", periods.get(0).from().toString());
                    args.put("to", periods.get(0).to().toString());
                }
                actions.add(new Action("product_stock", args));
            }
        }
        if (actions.isEmpty()) actions.add(new Action("documents", json.createObjectNode().put("query", question)));
        return new Route(actions, dates, legal);
    }

    /** No period: today (sales tools need one). */
    private void addPerPeriod(List<Action> actions, String tool, List<DateRange> periods, ObjectNode extra) {
        List<DateRange> each = periods.isEmpty() ? List.of(new DateRange(today(), today())) : periods;
        for (DateRange period : each) {
            ObjectNode args = extra == null ? json.createObjectNode() : extra.deepCopy();
            args.put("from", period.from().toString());
            args.put("to", period.to().toString());
            actions.add(new Action(tool, args));
        }
    }

    private static String orderStatus(String folded) {
        if (folded.contains("huy")) return "CANCELLED";
        if (folded.contains("hoan tat") || folded.contains("hoan thanh")) return "COMPLETED";
        if (folded.contains("cho thanh toan") || folded.contains("chua thanh toan")) return "AWAITING_PAYMENT";
        if (folded.contains("tra hang")) return "RETURNED";
        return null;
    }

    // ---- dates -----------------------------------------------------------------------------------------------------

    private record Found(int start, int end, DateRange range) {
    }

    /** Periods in the order they appear; a range "từ X đến Y" counts once. */
    List<DateRange> dates(String folded) {
        List<Found> found = new ArrayList<>();
        Matcher range = RANGE.matcher(folded);
        while (range.find()) {
            List<DateRange> from = singles(" " + range.group(1) + " ");
            List<DateRange> to = singles(" " + range.group(2) + " ");
            if (from.size() == 1 && to.size() == 1) {
                add(found, range.start(), range.end(), ordered(from.get(0).from(), to.get(0).to()));
            }
        }
        for (Found single : singleMatches(folded)) add(found, single.start(), single.end(), single.range());
        return found.stream().sorted(Comparator.comparingInt(Found::start)).map(Found::range).distinct().toList();
    }

    private List<DateRange> singles(String text) {
        return singleMatches(text).stream().map(Found::range).toList();
    }

    private List<Found> singleMatches(String text) {
        List<Found> found = new ArrayList<>();
        LocalDate today = today();
        for (Matcher m = DMY.matcher(text); m.find(); ) {
            LocalDate day = dayMonth(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            if (day != null) add(found, m.start(), m.end(), new DateRange(day, day));
        }
        for (Matcher m = ISO.matcher(text); m.find(); ) {
            LocalDate day = date(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            if (day != null) add(found, m.start(), m.end(), new DateRange(day, day));
        }
        for (Matcher m = WORDS.matcher(text); m.find(); ) {
            int year = m.group(3) == null ? today.getYear() : Integer.parseInt(m.group(3));
            LocalDate day = date(year, Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
            if (day != null) add(found, m.start(), m.end(), new DateRange(day, day));
        }
        for (Matcher m = MONTH.matcher(text); m.find(); ) {
            int month = Integer.parseInt(m.group(1));
            int year = m.group(2) == null ? today.getYear() : Integer.parseInt(m.group(2));
            if (month < 1 || month > 12) continue;
            YearMonth ym = YearMonth.of(year, month);
            add(found, m.start(), m.end(), new DateRange(ym.atDay(1), min(ym.atEndOfMonth(), today)));
        }
        for (Matcher m = DM.matcher(text); m.find(); ) {
            LocalDate day = dayMonth(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), today.getYear());
            if (day != null) add(found, m.start(), m.end(), new DateRange(day, day));
        }
        for (Matcher m = LAST_DAYS.matcher(text); m.find(); ) {
            int days = Math.max(1, Integer.parseInt(m.group(1)));
            add(found, m.start(), m.end(), new DateRange(today.minusDays(days - 1L), today));
        }
        for (Matcher m = RELATIVE.matcher(text); m.find(); ) {
            add(found, m.start(), m.end(), relative(m.group(1), today));
        }
        return found;
    }

    private static DateRange relative(String word, LocalDate today) {
        return switch (word) {
            case "hom qua" -> new DateRange(today.minusDays(1), today.minusDays(1));
            case "hom kia" -> new DateRange(today.minusDays(2), today.minusDays(2));
            case "tuan nay" -> new DateRange(today.with(DayOfWeek.MONDAY), today);
            case "tuan truoc", "tuan roi" -> new DateRange(today.with(DayOfWeek.MONDAY).minusWeeks(1),
                    today.with(DayOfWeek.MONDAY).minusDays(1));
            case "thang nay" -> new DateRange(today.withDayOfMonth(1), today);
            case "thang truoc", "thang roi" -> {
                YearMonth previous = YearMonth.from(today).minusMonths(1);
                yield new DateRange(previous.atDay(1), previous.atEndOfMonth());
            }
            case "nam nay" -> new DateRange(today.withDayOfYear(1), today);
            case "nam ngoai", "nam truoc" -> new DateRange(today.minusYears(1).withDayOfYear(1),
                    today.minusYears(1).withMonth(12).withDayOfMonth(31));
            default -> new DateRange(today, today);
        };
    }

    /** Vietnamese order (day first) unless the second number cannot be a month while the first can ("12/20/2026"). */
    private static LocalDate dayMonth(int first, int second, int year) {
        if (second > 12 && first <= 12) return date(year, first, second);
        return date(year, second, first);
    }

    private static LocalDate date(int year, int month, int day) {
        try {
            return LocalDate.of(year, month, day);
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** Keeps the first match of overlapping ones ("12/20/2026" is not also "20/20"). */
    private static void add(List<Found> found, int start, int end, DateRange range) {
        for (Found f : found) {
            if (start < f.end() && f.start() < end) return;
        }
        found.add(new Found(start, end, range));
    }

    private static DateRange ordered(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? new DateRange(b, a) : new DateRange(a, b);
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    // ---- staff and catalogue ---------------------------------------------------------------------------------------

    private static boolean isStaffQuestion(String question, String words) {
        return (containsAny(words, STAFF_NOUNS) && containsAny(words, STAFF_ASKS)) || words.contains(" phan quyen ")
                || words.contains(" quyen han ")
                // "Quyền của Lê Lan là gì?" names the person instead of saying "nhân viên".
                || ((words.contains(" quyen ") || words.contains(" vai tro ")) && staffName(question) != null);
    }

    private ObjectNode staffArgs(String question, String words) {
        ObjectNode args = json.createObjectNode();
        if (words.contains(" quyen ")) args.put("permissions", true);
        boolean everyone = words.contains(" tinh ca ") || words.contains(" ke ca ") || words.contains(" bao gom ") || words.contains(" gom ca ");
        if (!everyone) {
            List<String> roles = new ArrayList<>();
            if (words.contains(" quan ly ")) roles.add("MANAGER");
            if (words.contains(" nhan vien kho ") || words.contains(" thu kho ")) roles.add("WAREHOUSE_STAFF");
            if (words.contains(" nhan vien ban hang ") || words.contains(" thu ngan ")) roles.add("SALES_STAFF");
            if (roles.size() == 1) args.put("role", roles.get(0));
        }
        String name = staffName(question);
        if (name != null) args.put("name", name);
        return args;
    }

    static String staffName(String question) {
        Matcher quoted = QUOTED.matcher(question);
        if (quoted.find()) return quoted.group(1).strip();
        Matcher m = STAFF_NAME.matcher(question);
        if (!m.find()) return null;
        String name = m.group(1).strip();
        String folded = VietnameseText.fold(name);
        for (String generic : List.of("moi", "tung", "cac", "tat ca", "nhan vien", "quan ly", "nhung", "toan bo", "nguoi", "ho", "cua hang")) {
            if (folded.equals(generic) || folded.startsWith(generic + " ")) return null;
        }
        return name.isEmpty() ? null : name;
    }

    /** Null when the question is not about the catalogue. */
    private ObjectNode catalogArgs(String question, String folded, String words, boolean stock, boolean salesIntent) {
        ObjectNode args = json.createObjectNode();
        boolean filtered = price(folded, args) | stockFilter(folded, words, args);
        String sort = words.contains(" re nhat ") || words.contains(" gia thap nhat ") ? "price_asc"
                : words.contains(" dat nhat ") || words.contains(" gia cao nhat ") ? "price_desc"
                : words.matches(".* ton(?: kho)? (?:it|thap) nhat .*") ? "stock_asc"
                : words.matches(".* ton(?: kho)? (?:nhieu|cao) nhat .*") ? "stock_desc" : null;
        if (sort != null) args.put("sort", sort);
        // "Hôm nay bán được bao nhiêu sản phẩm?" asks for sales figures, not the catalogue.
        boolean about = filtered || sort != null || stock || containsAny(words, PRICE_WORDS)
                || (!salesIntent && containsAny(words, PRODUCT_NOUNS) && containsAny(words, PRODUCT_ASKS));
        if (!about) return null;
        String product = product(question);
        if (product != null && !NUMBER_ONLY.matcher(product).matches()) args.put("query", product);
        Matcher category = CATEGORY.matcher(question);
        if (category.find()) args.put("category", category.group(1).strip());
        return args;
    }

    private static boolean price(String folded, ObjectNode args) {
        Matcher m = PRICE.matcher(folded);
        boolean found = m.find() && m.group(2) != null;
        if (!found) {
            m = PRICE_BARE.matcher(folded);
            found = m.find();
        }
        if (!found) return false;
        String comparator = m.group(1);
        Long amount = amount(m.group(2), m.group(3));
        Long upper = m.group(4) == null ? null : amount(m.group(4), m.group(5) != null ? m.group(5) : m.group(3));
        if (amount == null) return false;
        if (upper != null) {
            args.put("minPrice", Math.min(amount, upper));
            args.put("maxPrice", Math.max(amount, upper));
        } else if (comparator == null) {
            args.put("minPrice", amount);
            args.put("maxPrice", amount);
        } else if (comparator.equals("tu") || ("|" + ABOVE + "|").contains("|" + comparator + "|")) {
            args.put("minPrice", amount);
        } else {
            args.put("maxPrice", amount);
        }
        return true;
    }

    /** "20k", "20.000", "20 nghìn", "1,5 triệu" in đồng; null when not a number. */
    static Long amount(String digits, String unit) {
        long scale = unit == null ? 1 : switch (unit) {
            case "k", "nghin", "ngan" -> 1_000;
            case "trieu", "tr" -> 1_000_000;
            default -> 1;
        };
        String number = digits.replaceAll("[.,]$", "");
        java.math.BigDecimal value;
        try {
            if (scale > 1 && number.matches("\\d+[.,]\\d{1,2}")) value = new java.math.BigDecimal(number.replace(',', '.'));
            else value = new java.math.BigDecimal(number.replaceAll("[.,]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
        return value.multiply(java.math.BigDecimal.valueOf(scale)).longValue();
    }

    private static boolean stockFilter(String folded, String words, ObjectNode args) {
        boolean found = false;
        // "sắp hết hàng" also contains "hết hàng".
        if (containsAny(words, LOW_STOCK)) {
            args.put("stock", "LOW");
            found = true;
        } else if (containsAny(words, OUT_OF_STOCK)) {
            args.put("stock", "OUT");
            found = true;
        }
        Matcher m = STOCK_LIMIT.matcher(folded);
        if (m.find()) {
            long limit = Long.parseLong(m.group(2));
            args.put(("|" + ABOVE + "|").contains("|" + m.group(1) + "|") ? "minStock" : "maxStock", limit);
            found = true;
        }
        return found;
    }

    // ---- product ---------------------------------------------------------------------------------------------------

    static String product(String question) {
        Matcher quoted = QUOTED.matcher(question);
        if (quoted.find()) return quoted.group(1).strip();
        Matcher m = PRODUCT.matcher(question);
        if (m.find()) {
            String name = m.group(1).strip();
            return name.isEmpty() ? null : name;
        }
        return null;
    }

    private static boolean containsAny(String folded, List<String> words) {
        return words.stream().anyMatch(folded::contains);
    }
}
