package com.ragpos.product_service.adapter.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerTest {

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	@Test
	void mapsAllFiveRejectionClassesWithStableCodeAndStatus() throws Exception {
		mvc.perform(get("/test/business-rejection"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.code").value("INVALID_PRICE"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"))
				.andExpect(jsonPath("$.fieldErrors.sellingPrice").value("Giá bán phải lớn hơn 0"));

		mvc.perform(get("/test/idempotency-conflict"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"))
				.andExpect(jsonPath("$.rejectionClass").value("IDEMPOTENCY_CONFLICT"));

		mvc.perform(get("/test/in-progress"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.code").value("IDEMPOTENCY_IN_PROGRESS"))
				.andExpect(jsonPath("$.rejectionClass").value("IN_PROGRESS"));

		mvc.perform(get("/test/transient"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.code").value("AUTH_SERVICE_UNAVAILABLE"))
				.andExpect(jsonPath("$.rejectionClass").value("TRANSIENT_OR_UNCERTAIN"));

		mvc.perform(get("/test/auth-error"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.status").value(403))
				.andExpect(jsonPath("$.code").value("FORBIDDEN"))
				.andExpect(jsonPath("$.rejectionClass").value("AUTH_OR_PERMISSION"));
	}

	@Test
	void mapsValidationErrorsToFieldErrorsWithDefinitiveBusinessRejection() throws Exception {
		mvc.perform(post("/test/validate")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"   \"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"))
				.andExpect(jsonPath("$.fieldErrors.name").exists());
	}

	@Test
	void hidesInternalDetailsAndStackTraceOnUnexpectedException() throws Exception {
		mvc.perform(get("/test/unexpected"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.status").value(500))
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
				.andExpect(jsonPath("$.rejectionClass").value("TRANSIENT_OR_UNCERTAIN"))
				.andExpect(jsonPath("$.message").value("Lỗi hệ thống tạm thời, vui lòng thử lại sau."));
	}

	@Test
	void mapsResponseStatusExceptionIntoStructuredApiErrorResponse() throws Exception {
		mvc.perform(get("/test/response-status-401"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.status").value(401))
				.andExpect(jsonPath("$.rejectionClass").value("AUTH_OR_PERMISSION"));

		// D2-08D: unclassified 409 ResponseStatusException is NOT blindly DEFINITIVE_BUSINESS_REJECTION
		mvc.perform(get("/test/response-status-409"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.rejectionClass").value("TRANSIENT_OR_UNCERTAIN"));
	}

	@RestController
	static class TestController {

		@GetMapping("/test/business-rejection")
		void businessRejection() {
			throw ProductException.badRequest("INVALID_PRICE", "Giá bán không hợp lệ",
					java.util.Map.of("sellingPrice", "Giá bán phải lớn hơn 0"));
		}

		@GetMapping("/test/idempotency-conflict")
		void idempotencyConflict() {
			throw ProductException.idempotencyConflict("Nội dung yêu cầu không khớp với khóa chống lặp đã dùng.");
		}

		@GetMapping("/test/in-progress")
		void inProgress() {
			throw ProductException.inProgress("Yêu cầu đang được xử lý.");
		}

		@GetMapping("/test/transient")
		void transientError() {
			throw ProductException.serviceUnavailable("AUTH_SERVICE_UNAVAILABLE", "Không thể kết nối dịch vụ xác thực.");
		}

		@GetMapping("/test/auth-error")
		void authError() {
			throw ProductException.forbidden("FORBIDDEN", "Không có quyền thực hiện thao tác.");
		}

		@PostMapping("/test/validate")
		void validate(@Valid @RequestBody SampleRequest request) {
		}

		@GetMapping("/test/unexpected")
		void unexpected() {
			throw new RuntimeException("SELECT * FROM secret_table WHERE password = 'leaked'");
		}

		@GetMapping("/test/response-status-401")
		void responseStatus401() {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Session expired");
		}

		@GetMapping("/test/response-status-409")
		void responseStatus409() {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Unclassified conflict");
		}
	}

	record SampleRequest(@NotBlank String name) {
	}
}
