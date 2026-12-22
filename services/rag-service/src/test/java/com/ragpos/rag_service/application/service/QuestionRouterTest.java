package com.ragpos.rag_service.application.service;

import com.ragpos.rag_service.application.service.QuestionRouter.Route;
import com.ragpos.rag_service.configuration.RagConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Routing without a model; "today" is Tuesday 22/12/2026 in the store's time zone. */
class QuestionRouterTest {

    private final QuestionRouter router = new QuestionRouter(JsonMapper.builder().build(),
            Clock.fixed(ZonedDateTime.of(2026, 12, 22, 10, 0, 0, 0, RagConfig.STORE_ZONE).toInstant(), RagConfig.STORE_ZONE));

    private List<String> actions(String question) {
        return router.route(question).actions().stream().map(a -> a.tool() + " " + a.args()).toList();
    }

    @Test
    void readsDatesInVietnameseAndUsOrder() {
        assertThat(actions("Thu nhập ngày 12/20/2026 là bao nhiêu?")).containsExactly("revenue {\"from\":\"2026-12-20\",\"to\":\"2026-12-20\"}");
        assertThat(actions("Doanh thu ngày 20/12/2026?")).containsExactly("revenue {\"from\":\"2026-12-20\",\"to\":\"2026-12-20\"}");
        assertThat(actions("doanh thu 2026-12-05")).containsExactly("revenue {\"from\":\"2026-12-05\",\"to\":\"2026-12-05\"}");
        assertThat(actions("doanh thu ngày 5 tháng 3")).containsExactly("revenue {\"from\":\"2026-03-05\",\"to\":\"2026-03-05\"}");
        assertThat(actions("doanh thu tháng 11/2026")).containsExactly("revenue {\"from\":\"2026-11-01\",\"to\":\"2026-11-30\"}");
        assertThat(actions("doanh thu từ 1/12 đến 15/12")).containsExactly("revenue {\"from\":\"2026-12-01\",\"to\":\"2026-12-15\"}");
        assertThat(actions("doanh thu 7 ngày qua")).containsExactly("revenue {\"from\":\"2026-12-16\",\"to\":\"2026-12-22\"}");
        assertThat(actions("Doanh thu tuần trước")).containsExactly("revenue {\"from\":\"2026-12-14\",\"to\":\"2026-12-20\"}");
    }

    @Test
    void comparesTwoPeriodsAndDefaultsToToday() {
        assertThat(actions("Doanh thu tháng trước so với tháng này thế nào?")).containsExactly(
                "revenue {\"from\":\"2026-11-01\",\"to\":\"2026-11-30\"}", "revenue {\"from\":\"2026-12-01\",\"to\":\"2026-12-22\"}");
        assertThat(actions("Hôm nay bán được bao nhiêu?")).containsExactly("revenue {\"from\":\"2026-12-22\",\"to\":\"2026-12-22\"}");
        assertThat(actions("Sản phẩm nào bán chạy nhất hôm qua?"))
                .containsExactly("top_products {\"sort\":\"quantity\",\"from\":\"2026-12-21\",\"to\":\"2026-12-21\"}");
    }

    @Test
    void ordersLatestOrByPeriodAndStatus() {
        assertThat(actions("Đơn hàng gần nhất là đơn nào?")).containsExactly("orders {}");
        assertThat(actions("Hôm nay có bao nhiêu đơn hàng?")).containsExactly("orders {\"from\":\"2026-12-22\",\"to\":\"2026-12-22\"}");
        assertThat(actions("Hôm qua có mấy đơn bị hủy?"))
                .containsExactly("orders {\"status\":\"CANCELLED\",\"from\":\"2026-12-21\",\"to\":\"2026-12-21\"}");
    }

    @Test
    void findsTheProductOfAStockQuestion() {
        assertThat(actions("Xuất nhập kho của sản phẩm ABC thế nào?")).containsExactly("product_stock {\"product\":\"ABC\"}");
        // Without movement words a stock question reads the catalogue with its stock.
        assertThat(actions("Tồn kho mặt hàng Bánh quy bơ còn bao nhiêu?")).containsExactly("catalog {\"query\":\"Bánh quy bơ\"}");
        assertThat(actions("Nhập kho \"Sữa tươi 1L\" tháng này"))
                .containsExactly("product_stock {\"product\":\"Sữa tươi 1L\",\"from\":\"2026-12-01\",\"to\":\"2026-12-22\"}");
    }

    @Test
    void legalAndOtherQuestionsSearchTheDocuments() {
        Route legal = router.route("Doanh thu bao nhiêu thì phải nộp thuế?");
        assertThat(legal.legal()).isTrue();
        assertThat(legal.actions()).extracting(QuestionRouter.Action::tool).containsExactly("documents");
        Route events = router.route("Sự kiện sắp tới của cửa hàng là gì?");
        assertThat(events.legal()).isFalse();
        assertThat(events.actions()).extracting(QuestionRouter.Action::tool).containsExactly("documents");
        // With a date, the same vocabulary asks for the store's own figures.
        assertThat(actions("Doanh thu tháng này để kê khai thuế")).containsExactly("revenue {\"from\":\"2026-12-01\",\"to\":\"2026-12-22\"}");
    }

    @Test
    void followUpKeepsTheSubjectWithTheNewPeriod() {
        Route followUp = router.followUp("Doanh thu hôm nay là bao nhiêu?", router.route("Còn hôm qua?").dates());
        assertThat(followUp.actions()).extracting(a -> a.tool() + " " + a.args())
                .containsExactly("revenue {\"from\":\"2026-12-21\",\"to\":\"2026-12-21\"}");
    }

    @Test
    void staffQuestionsReadTheAccountsAndTheirPermissions() {
        assertThat(actions("Hiện có bao nhiêu tài khoản nhân viên, tính cả quản lý?")).containsExactly("staff {}");
        assertThat(actions("Quyền cụ thể của từng nhân viên?")).containsExactly("staff {\"permissions\":true}");
        assertThat(actions("Quyền của Lê Lan là gì?")).containsExactly("staff {\"permissions\":true,\"name\":\"Lê Lan\"}");
        assertThat(actions("Danh sách quản lý của cửa hàng")).containsExactly("staff {\"role\":\"MANAGER\"}");
        // A question about a rule for staff is a document question.
        assertThat(actions("Nhân viên ca sáng có mặt lúc mấy giờ?")).extracting(a -> a.split(" ")[0]).containsExactly("documents");
    }

    @Test
    void catalogueQuestionsFilterByPriceStockCategoryAndName() {
        assertThat(actions("Sản phẩm nào giá dưới 20k?")).containsExactly("catalog {\"maxPrice\":20000}");
        assertThat(actions("Mặt hàng giá từ 10.000 đến 30.000 đồng"))
                .containsExactly("catalog {\"minPrice\":10000,\"maxPrice\":30000}");
        assertThat(actions("Có sản phẩm nào giá trên 1,5 triệu không?")).containsExactly("catalog {\"minPrice\":1500000}");
        assertThat(actions("Những mặt hàng nào sắp hết hàng?")).containsExactly("catalog {\"stock\":\"LOW\"}");
        assertThat(actions("Mặt hàng nào đã hết hàng?")).containsExactly("catalog {\"stock\":\"OUT\"}");
        assertThat(actions("Sản phẩm nào tồn kho dưới 10?")).containsExactly("catalog {\"maxStock\":10}");
        assertThat(actions("Giá của Bánh ABC là bao nhiêu?")).containsExactly("catalog {\"query\":\"Bánh ABC\"}");
        assertThat(actions("Sản phẩm rẻ nhất trong danh mục Bánh kẹo"))
                .containsExactly("catalog {\"sort\":\"price_asc\",\"category\":\"Bánh kẹo\"}");
        assertThat(actions("Cửa hàng có bao nhiêu sản phẩm?")).containsExactly("catalog {}");
        // Sales figures and document questions stay where they were.
        assertThat(actions("Hôm nay bán được bao nhiêu sản phẩm?")).containsExactly("revenue {\"from\":\"2026-12-22\",\"to\":\"2026-12-22\"}");
        assertThat(actions("Chính sách đổi trả sản phẩm của cửa hàng")).extracting(a -> a.split(" ")[0]).containsExactly("documents");
    }

    @Test
    void readsAmountsWrittenInVietnamese() {
        assertThat(QuestionRouter.amount("20", "k")).isEqualTo(20_000L);
        assertThat(QuestionRouter.amount("20.000", null)).isEqualTo(20_000L);
        assertThat(QuestionRouter.amount("1,5", "trieu")).isEqualTo(1_500_000L);
        assertThat(QuestionRouter.amount("15", "nghin")).isEqualTo(15_000L);
    }
}
