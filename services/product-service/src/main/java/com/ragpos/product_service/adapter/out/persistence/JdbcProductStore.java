package com.ragpos.product_service.adapter.out.persistence;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.product_service.application.port.out.ProductStore;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Repository
public class JdbcProductStore implements ProductStore {

	private static final String SOURCE_SERVICE = "product-service";

	private static final String SELECT_PRODUCT_VIEW = """
			SELECT p.product_id,
			       p.tenant_id,
			       p.category_id,
			       c.category_name,
			       p.sku,
			       p.barcode,
			       p.product_name,
			       p.unit_code,
			       p.quantity_scale,
			       p.selling_price,
			       p.currency,
			       p.status,
			       p.version,
			       p.price_updated_at,
			       p.modified_by,
			       p.created_at,
			       p.updated_at,
			       i.intent_type,
			       i.status AS intent_status,
			       i.initial_quantity,
			       i.inventory_voucher_id,
			       i.last_error
			FROM products p
			LEFT JOIN categories c ON c.tenant_id = p.tenant_id AND c.category_id = p.category_id
			LEFT JOIN product_initial_stock_intents i ON i.tenant_id = p.tenant_id AND i.product_id = p.product_id
			""";

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final SkuSequenceGenerator skuGenerator;
	private final ObjectMapper objectMapper;

	public JdbcProductStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			SkuSequenceGenerator skuGenerator,
			ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.skuGenerator = skuGenerator;
		this.objectMapper = objectMapper;
	}

	@Override
	@Transactional
	public CreatePersistenceResult create(CreatePersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplay(
				cmd.tenantId(), ProductOperationType.CREATE_PRODUCT, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE);
		if (!claim.claimed()) {
			StoredProductOpResult stored = deserializeOpResult(claim.existingResultJson());
			ProductView snapshot = stored.snapshot();
			if (snapshot == null) {
				snapshot = findProductViewById(cmd.tenantId(), stored.productId())
						.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm đã tạo."));
				return new CreatePersistenceResult(snapshot, false, stored.stockInRequestKey());
			}
			// D3-09C: Replay returns exact creation snapshot, refreshing ONLY live initial stock state per P14.
			ProductView refreshed = refreshInitialStockState(cmd.tenantId(), snapshot);
			return new CreatePersistenceResult(refreshed, false, stored.stockInRequestKey());
		}

		if (cmd.categoryId() != null) {
			validateAndLockActiveCategory(cmd.tenantId(), cmd.categoryId());
		}

		String resolvedSku;
		if (cmd.manualSku() == null) {
			resolvedSku = skuGenerator.nextAvailableSku(cmd.tenantId());
		} else {
			skuGenerator.lockSequenceForManualSkuIfFormatted(cmd.tenantId(), cmd.manualSku());
			resolvedSku = cmd.manualSku();
		}

		if (cmd.barcode() != null) {
			Boolean barcodeReserved = jdbc.sql("""
					SELECT EXISTS (
					    SELECT 1 FROM product_barcode_history
					    WHERE tenant_id = :tenantId AND barcode = :barcode
					)
					""")
					.param("tenantId", cmd.tenantId())
					.param("barcode", cmd.barcode())
					.query(Boolean.class)
					.single();
			if (Boolean.TRUE.equals(barcodeReserved)) {
				throw ProductException.conflict(
						"BARCODE_RESERVED", "Mã vạch đã được sử dụng hoặc bảo lưu trong hộ kinh doanh.");
			}
		}

		UUID productId;
		try {
			productId = jdbc.sql("""
					INSERT INTO products (
					    tenant_id, category_id, sku, barcode, product_name,
					    unit_code, quantity_scale, selling_price, currency, status, modified_by
					)
					VALUES (
					    :tenantId, :categoryId, :sku, :barcode, :productName,
					    :unitCode, :quantityScale, :sellingPrice, 'VND', 'ACTIVE', :modifiedBy
					)
					RETURNING product_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("categoryId", cmd.categoryId())
					.param("sku", resolvedSku)
					.param("barcode", cmd.barcode())
					.param("productName", cmd.productName())
					.param("unitCode", cmd.unitCode())
					.param("quantityScale", cmd.quantityScale())
					.param("sellingPrice", cmd.sellingPrice())
					.param("modifiedBy", cmd.actorUserId())
					.query(UUID.class)
					.single();
		} catch (DataIntegrityViolationException ex) {
			throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
		}

		if (cmd.barcode() != null) {
			try {
				jdbc.sql("""
						INSERT INTO product_barcode_history (
						    tenant_id, product_id, barcode, is_current, changed_by
						)
						VALUES (:tenantId, :productId, :barcode, true, :changedBy)
						""")
						.param("tenantId", cmd.tenantId())
						.param("productId", productId)
						.param("barcode", cmd.barcode())
						.param("changedBy", cmd.actorUserId())
						.update();
			} catch (DataIntegrityViolationException ex) {
				throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
			}
		}

		String stockInRequestKey = (cmd.initialStockIntentType() == InitialStockIntentType.ZERO_BALANCE_INIT
				? "init0:" : "init-pos:") + productId + ":v1";

		jdbc.sql("""
				INSERT INTO product_initial_stock_intents (
				    product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				    attempt_version, initial_quantity, status, attempt_actor_id, created_by
				)
				VALUES (
				    :productId, :tenantId, :intentType, :createRequestKey, :stockInRequestKey,
				    1, :initialQuantity, 'PENDING', :attemptActorId, :createdBy
				)
				""")
				.param("productId", productId)
				.param("tenantId", cmd.tenantId())
				.param("intentType", cmd.initialStockIntentType().name())
				.param("createRequestKey", cmd.requestKey())
				.param("stockInRequestKey", stockInRequestKey)
				.param("initialQuantity", cmd.initialQuantity())
				.param("attemptActorId", cmd.actorUserId())
				.param("createdBy", cmd.actorUserId())
				.update();

		ProductView createdView = findProductViewById(cmd.tenantId(), productId).orElseThrow();
		insertChangeLog(cmd.tenantId(), productId, "CREATE", null, ProductAuditSnapshot.from(createdView), cmd.actorUserId());

		StoredProductOpResult opResult = new StoredProductOpResult(
				productId, productId, resolvedSku, resolvedSku, stockInRequestKey, createdView);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(opResult));

		return new CreatePersistenceResult(createdView, true, stockInRequestKey);
	}

	@Override
	@Transactional
	public ProductView update(UpdatePersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplay(
				cmd.tenantId(), ProductOperationType.UPDATE_PRODUCT, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, cmd.productId());
		if (!claim.claimed()) {
			return deserializeOpResult(claim.existingResultJson()).snapshot();
		}

		LockedProductRow before = lockProductForUpdate(cmd.tenantId(), cmd.productId())
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));

		if (before.version() != cmd.expectedVersion()) {
			throw ProductException.conflict(
					"VERSION_CONFLICT", "Sản phẩm đã được cập nhật bởi thao tác khác; vui lòng tải lại dữ liệu mới nhất.");
		}

		UUID targetCategoryId = cmd.updateCategory() ? cmd.categoryId() : before.categoryId();
		if (cmd.updateCategory() && targetCategoryId != null && !targetCategoryId.equals(before.categoryId())) {
			validateAndLockActiveCategory(cmd.tenantId(), targetCategoryId);
		}

		String targetBarcode = cmd.updateBarcode() ? cmd.barcode() : before.barcode();
		if (!Objects.equals(before.barcode(), targetBarcode)) {
			updateBarcodeHistory(cmd.tenantId(), cmd.productId(), targetBarcode, cmd.actorUserId());
		}

		boolean priceChanged = before.sellingPrice().compareTo(cmd.sellingPrice()) != 0;
		try {
			jdbc.sql("""
					UPDATE products
					SET product_name = :productName,
					    barcode = :barcode,
					    category_id = :categoryId,
					    selling_price = :sellingPrice,
					    version = version + 1,
					    price_updated_at = CASE WHEN :priceChanged THEN now() ELSE price_updated_at END,
					    modified_by = :modifiedBy,
					    updated_at = now()
					WHERE tenant_id = :tenantId AND product_id = :productId AND version = :expectedVersion
					""")
					.param("productName", cmd.productName())
					.param("barcode", targetBarcode)
					.param("categoryId", targetCategoryId)
					.param("sellingPrice", cmd.sellingPrice())
					.param("priceChanged", priceChanged)
					.param("modifiedBy", cmd.actorUserId())
					.param("tenantId", cmd.tenantId())
					.param("productId", cmd.productId())
					.param("expectedVersion", cmd.expectedVersion())
					.update();
		} catch (DataIntegrityViolationException ex) {
			throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
		}

		ProductView after = findProductViewById(cmd.tenantId(), cmd.productId()).orElseThrow();
		insertChangeLog(
				cmd.tenantId(), cmd.productId(), "UPDATE",
				ProductAuditSnapshot.fromLocked(before), ProductAuditSnapshot.from(after), cmd.actorUserId());

		StoredProductOpResult opResult = new StoredProductOpResult(
				after.productId(), after.productId(), after.sku(), after.sku(), null, after);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(opResult));
		return after;
	}

	@Override
	@Transactional
	public ProductView changeStatus(ChangeStatusPersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplay(
				cmd.tenantId(), ProductOperationType.CHANGE_PRODUCT_STATUS, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, cmd.productId());
		if (!claim.claimed()) {
			return deserializeOpResult(claim.existingResultJson()).snapshot();
		}

		LockedProductRow before = lockProductForUpdate(cmd.tenantId(), cmd.productId())
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));

		if (before.version() != cmd.expectedVersion()) {
			throw ProductException.conflict(
					"VERSION_CONFLICT", "Sản phẩm đã được cập nhật bởi thao tác khác; vui lòng tải lại dữ liệu mới nhất.");
		}

		jdbc.sql("""
				UPDATE products
				SET status = :status,
				    version = version + 1,
				    price_updated_at = now(),
				    modified_by = :modifiedBy,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId AND version = :expectedVersion
				""")
				.param("status", cmd.targetStatus().name())
				.param("modifiedBy", cmd.actorUserId())
				.param("tenantId", cmd.tenantId())
				.param("productId", cmd.productId())
				.param("expectedVersion", cmd.expectedVersion())
				.update();

		ProductView after = findProductViewById(cmd.tenantId(), cmd.productId()).orElseThrow();
		String action = cmd.targetStatus() == ProductStatus.DISCONTINUED ? "DISCONTINUE" : "REACTIVATE";
		insertChangeLog(
				cmd.tenantId(), cmd.productId(), action,
				ProductAuditSnapshot.fromLocked(before), ProductAuditSnapshot.from(after), cmd.actorUserId());

		StoredProductOpResult opResult = new StoredProductOpResult(
				after.productId(), after.productId(), after.status().name(), after.sku(), null, after);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(opResult));
		return after;
	}

	@Override
	public PagedResult<ProductView> search(SearchFilter filter) {
		StringBuilder where = new StringBuilder(" WHERE p.tenant_id = :tenantId ");
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("tenantId", filter.tenantId());
		appendFilters(where, params, filter.query(), filter.categoryId(), filter.status());

		JdbcClient.StatementSpec countSpec = jdbc.sql("SELECT count(*) FROM products p " + where);
		for (Map.Entry<String, Object> entry : params.entrySet()) {
			countSpec = countSpec.param(entry.getKey(), entry.getValue());
		}
		long total = countSpec.query(Long.class).single();

		String listSql = SELECT_PRODUCT_VIEW + where
				+ " ORDER BY p.created_at DESC, p.product_id ASC LIMIT :limit OFFSET :offset";
		JdbcClient.StatementSpec listSpec = jdbc.sql(listSql);
		for (Map.Entry<String, Object> entry : params.entrySet()) {
			listSpec = listSpec.param(entry.getKey(), entry.getValue());
		}
		listSpec = listSpec.param("limit", filter.size()).param("offset", (long) filter.page() * filter.size());
		List<ProductView> items = listSpec.query(JdbcProductStore::mapProductView).list();

		int totalPages = total == 0 ? 0 : (int) ((total + filter.size() - 1) / filter.size());
		return new PagedResult<>(items, filter.page(), filter.size(), total, totalPages);
	}

	@Override
	public Optional<ProductDetailView> findDetail(UUID tenantId, UUID productId, int maxChanges) {
		Optional<ProductView> productOpt = findProductViewById(tenantId, productId);
		if (productOpt.isEmpty()) {
			return Optional.empty();
		}
		List<ProductChangeLogView> changes = jdbc.sql("""
				SELECT log_id, action, before_data::text AS before_data, after_data::text AS after_data,
				       actor_user_id, occurred_at
				FROM product_change_logs
				WHERE tenant_id = :tenantId AND product_id = :productId
				ORDER BY occurred_at DESC
				LIMIT :limit
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("limit", maxChanges)
				.query((rs, rowNum) -> new ProductChangeLogView(
						rs.getObject("log_id", UUID.class),
						rs.getString("action"),
						rs.getString("before_data"),
						rs.getString("after_data"),
						rs.getObject("actor_user_id", UUID.class),
						toInstant(rs.getTimestamp("occurred_at"))))
				.list();
		return Optional.of(new ProductDetailView(productOpt.get(), changes));
	}

	@Override
	public List<ProductExportRow> exportAll(ExportFilter filter) {
		StringBuilder where = new StringBuilder(" WHERE p.tenant_id = :tenantId ");
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("tenantId", filter.tenantId());
		appendFilters(where, params, filter.query(), filter.categoryId(), filter.status());

		String sql = """
				SELECT p.sku, p.barcode, p.product_name, c.category_name, p.unit_code,
				       p.selling_price, p.currency, p.status
				FROM products p
				LEFT JOIN categories c ON c.tenant_id = p.tenant_id AND c.category_id = p.category_id
				""" + where + " ORDER BY p.sku ASC, p.product_id ASC";

		JdbcClient.StatementSpec spec = jdbc.sql(sql);
		for (Map.Entry<String, Object> entry : params.entrySet()) {
			spec = spec.param(entry.getKey(), entry.getValue());
		}
		return spec.query((rs, rowNum) -> new ProductExportRow(
				rs.getString("sku"),
				rs.getString("barcode"),
				rs.getString("product_name"),
				rs.getString("category_name"),
				rs.getString("unit_code"),
				rs.getBigDecimal("selling_price"),
				rs.getString("currency").trim(),
				ProductStatus.valueOf(rs.getString("status"))))
				.list();
	}

	@Override
	public Optional<ProductSnapshot> findInternalById(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT product_id, tenant_id, sku, barcode, product_name, unit_code, quantity_scale,
				       selling_price, currency, status, version, price_updated_at
				FROM products
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcProductStore::mapSnapshot)
				.optional();
	}

	@Override
	public Map<UUID, ProductSnapshot> batchLookup(UUID tenantId, Collection<UUID> productIds) {
		List<UUID> idList = new ArrayList<>(productIds);
		if (idList.isEmpty()) {
			return Map.of();
		}
		List<ProductSnapshot> rows = jdbc.sql("""
				SELECT product_id, tenant_id, sku, barcode, product_name, unit_code, quantity_scale,
				       selling_price, currency, status, version, price_updated_at
				FROM products
				WHERE tenant_id = :tenantId AND product_id IN (:productIds)
				""")
				.param("tenantId", tenantId)
				.param("productIds", idList)
				.query(JdbcProductStore::mapSnapshot)
				.list();
		Map<UUID, ProductSnapshot> result = new LinkedHashMap<>();
		for (ProductSnapshot row : rows) {
			result.put(row.productId(), row);
		}
		return result;
	}

	@Override
	public List<ProductSnapshot> internalLookup(
			UUID tenantId,
			String query,
			String barcode,
			boolean activeOnly,
			int limit) {
		StringBuilder sql = new StringBuilder("""
				SELECT product_id, tenant_id, sku, barcode, product_name, unit_code, quantity_scale,
				       selling_price, currency, status, version, price_updated_at
				FROM products
				WHERE tenant_id = :tenantId
				""");
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("tenantId", tenantId);

		if (activeOnly) {
			sql.append(" AND status = 'ACTIVE' ");
		}
		if (barcode != null) {
			sql.append(" AND barcode = :barcode ");
			params.put("barcode", barcode);
		}
		if (query != null) {
			sql.append(" AND (product_name ILIKE :likeQuery OR sku ILIKE :likeQuery OR barcode = :exactQuery OR product_id::text = :exactQuery) ");
			params.put("likeQuery", "%" + query + "%");
			params.put("exactQuery", query);
		}
		sql.append(" ORDER BY product_name ASC, product_id ASC LIMIT :limit");
		params.put("limit", limit);

		JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
		for (Map.Entry<String, Object> entry : params.entrySet()) {
			spec = spec.param(entry.getKey(), entry.getValue());
		}
		return spec.query(JdbcProductStore::mapSnapshot).list();
	}

	@Override
	public CatalogPage internalCatalogPage(
			UUID tenantId,
			String query,
			boolean activeOnly,
			UUID afterProductId,
			int size) {
		StringBuilder sql = new StringBuilder("""
				SELECT product_id, tenant_id, sku, barcode, product_name, unit_code, quantity_scale,
				       selling_price, currency, status, version, price_updated_at
				FROM products
				WHERE tenant_id = :tenantId
				""");
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("tenantId", tenantId);

		if (activeOnly) {
			sql.append(" AND status = 'ACTIVE' ");
		}
		if (query != null) {
			sql.append(" AND (product_name ILIKE :likeQuery OR sku ILIKE :likeQuery OR barcode = :exactQuery OR product_id::text = :exactQuery) ");
			params.put("likeQuery", "%" + query + "%");
			params.put("exactQuery", query);
		}
		if (afterProductId != null) {
			sql.append(" AND product_id > :afterProductId ");
			params.put("afterProductId", afterProductId);
		}
		sql.append(" ORDER BY product_id ASC LIMIT :fetchLimit");
		params.put("fetchLimit", size + 1);

		JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
		for (Map.Entry<String, Object> entry : params.entrySet()) {
			spec = spec.param(entry.getKey(), entry.getValue());
		}
		List<ProductSnapshot> fetched = spec.query(JdbcProductStore::mapSnapshot).list();
		boolean hasMore = fetched.size() > size;
		List<ProductSnapshot> pageItems = hasMore ? fetched.subList(0, size) : fetched;
		UUID nextCursor = hasMore && !pageItems.isEmpty() ? pageItems.get(pageItems.size() - 1).productId() : null;
		return new CatalogPage(List.copyOf(pageItems), nextCursor, hasMore);
	}

	public Optional<ProductView> findProductViewById(UUID tenantId, UUID productId) {
		return jdbc.sql(SELECT_PRODUCT_VIEW + " WHERE p.tenant_id = :tenantId AND p.product_id = :productId")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcProductStore::mapProductView)
				.optional();
	}

	private void validateAndLockActiveCategory(UUID tenantId, UUID categoryId) {
		String status = jdbc.sql("""
				SELECT status FROM categories
				WHERE tenant_id = :tenantId AND category_id = :categoryId
				FOR SHARE
				""")
				.param("tenantId", tenantId)
				.param("categoryId", categoryId)
				.query(String.class)
				.optional()
				.orElseThrow(() -> ProductException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục."));

		if (!CategoryStatus.ACTIVE.name().equals(status)) {
			throw ProductException.badRequest(
					"CATEGORY_INACTIVE", "Không thể gán sản phẩm vào danh mục đã ngừng sử dụng.");
		}
	}

	private Optional<LockedProductRow> lockProductForUpdate(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT product_id, tenant_id, category_id, sku, barcode, product_name,
				       unit_code, quantity_scale, selling_price, currency, status, version, price_updated_at
				FROM products
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new LockedProductRow(
						rs.getObject("product_id", UUID.class),
						rs.getObject("tenant_id", UUID.class),
						rs.getObject("category_id", UUID.class),
						rs.getString("sku"),
						rs.getString("barcode"),
						rs.getString("product_name"),
						rs.getString("unit_code"),
						rs.getInt("quantity_scale"),
						rs.getBigDecimal("selling_price"),
						rs.getString("currency").trim(),
						ProductStatus.valueOf(rs.getString("status")),
						rs.getLong("version"),
						toInstant(rs.getTimestamp("price_updated_at"))))
				.optional();
	}

	private void updateBarcodeHistory(UUID tenantId, UUID productId, String newBarcode, UUID actorUserId) {
		jdbc.sql("""
				UPDATE product_barcode_history
				SET is_current = false
				WHERE tenant_id = :tenantId AND product_id = :productId AND is_current = true
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.update();

		if (newBarcode == null) {
			return;
		}

		Optional<UUID> existingOwner = jdbc.sql("""
				SELECT product_id
				FROM product_barcode_history
				WHERE tenant_id = :tenantId AND barcode = :barcode
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("barcode", newBarcode)
				.query(UUID.class)
				.optional();

		if (existingOwner.isPresent()) {
			if (!existingOwner.get().equals(productId)) {
				throw ProductException.conflict(
						"BARCODE_RESERVED", "Mã vạch đã được sử dụng hoặc bảo lưu cho sản phẩm khác trong hộ kinh doanh.");
			}
			jdbc.sql("""
					UPDATE product_barcode_history
					SET is_current = true, changed_by = :changedBy, changed_at = now()
					WHERE tenant_id = :tenantId AND barcode = :barcode
					""")
					.param("changedBy", actorUserId)
					.param("tenantId", tenantId)
					.param("barcode", newBarcode)
					.update();
			return;
		}

		try {
			jdbc.sql("""
					INSERT INTO product_barcode_history (
					    tenant_id, product_id, barcode, is_current, changed_by
					)
					VALUES (:tenantId, :productId, :barcode, true, :changedBy)
					""")
					.param("tenantId", tenantId)
					.param("productId", productId)
					.param("barcode", newBarcode)
					.param("changedBy", actorUserId)
					.update();
		} catch (DataIntegrityViolationException ex) {
			throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
		}
	}

	private void insertChangeLog(
			UUID tenantId,
			UUID productId,
			String action,
			ProductAuditSnapshot before,
			ProductAuditSnapshot after,
			UUID actorUserId) {
		String beforeJson = before == null ? null : objectMapper.writeValueAsString(before);
		String afterJson = after == null ? null : objectMapper.writeValueAsString(after);
		jdbc.sql("""
				INSERT INTO product_change_logs (
				    tenant_id, product_id, action, before_data, after_data, actor_user_id
				)
				VALUES (
				    :tenantId, :productId, :action,
				    CAST(:beforeData AS JSONB), CAST(:afterData AS JSONB), :actorUserId
				)
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("action", action)
				.param("beforeData", beforeJson)
				.param("afterData", afterJson)
				.param("actorUserId", actorUserId)
				.update();
	}

	private static void appendFilters(
			StringBuilder where,
			Map<String, Object> params,
			String query,
			UUID categoryId,
			ProductStatus status) {
		if (query != null) {
			where.append(" AND (p.product_name ILIKE :likeQuery OR p.sku ILIKE :likeQuery OR p.barcode = :exactQuery OR p.product_id::text = :exactQuery) ");
			params.put("likeQuery", "%" + query + "%");
			params.put("exactQuery", query);
		}
		if (categoryId != null) {
			where.append(" AND p.category_id = :categoryId ");
			params.put("categoryId", categoryId);
		}
		if (status != null) {
			where.append(" AND p.status = :status ");
			params.put("status", status.name());
		}
	}

	private ProductView refreshInitialStockState(UUID tenantId, ProductView snapshot) {
		return jdbc.sql("""
				SELECT intent_type, status, initial_quantity, inventory_voucher_id, last_error
				FROM product_initial_stock_intents
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("tenantId", tenantId)
				.param("productId", snapshot.productId())
				.query((rs, rowNum) -> {
					String rawType = rs.getString("intent_type");
					String rawStatus = rs.getString("status");
					return new ProductView(
							snapshot.productId(),
							snapshot.tenantId(),
							snapshot.categoryId(),
							snapshot.categoryName(),
							snapshot.sku(),
							snapshot.barcode(),
							snapshot.productName(),
							snapshot.unitCode(),
							snapshot.quantityScale(),
							snapshot.sellingPrice(),
							snapshot.currency(),
							snapshot.status(),
							snapshot.version(),
							snapshot.priceUpdatedAt(),
							snapshot.modifiedBy(),
							snapshot.createdAt(),
							snapshot.updatedAt(),
							rawType == null ? null : InitialStockIntentType.valueOf(rawType),
							rawStatus == null ? null : InitialStockStatus.valueOf(rawStatus),
							rs.getBigDecimal("initial_quantity"),
							rs.getObject("inventory_voucher_id", UUID.class),
							rs.getString("last_error"));
				})
				.optional()
				.orElse(snapshot);
	}

	private StoredProductOpResult deserializeOpResult(String json) {
		if (json == null || json.isBlank()) {
			throw ProductException.serviceUnavailable("OPERATION_RESULT_MISSING", "Không thể đọc kết quả thao tác đã lưu.");
		}
		return objectMapper.readValue(json, StoredProductOpResult.class);
	}

	private static ProductView mapProductView(ResultSet rs, int rowNum) throws SQLException {
		String rawIntentType = rs.getString("intent_type");
		String rawIntentStatus = rs.getString("intent_status");
		return new ProductView(
				rs.getObject("product_id", UUID.class),
				rs.getObject("tenant_id", UUID.class),
				rs.getObject("category_id", UUID.class),
				rs.getString("category_name"),
				rs.getString("sku"),
				rs.getString("barcode"),
				rs.getString("product_name"),
				rs.getString("unit_code"),
				rs.getInt("quantity_scale"),
				rs.getBigDecimal("selling_price"),
				rs.getString("currency").trim(),
				ProductStatus.valueOf(rs.getString("status")),
				rs.getLong("version"),
				toInstant(rs.getTimestamp("price_updated_at")),
				rs.getObject("modified_by", UUID.class),
				toInstant(rs.getTimestamp("created_at")),
				toInstant(rs.getTimestamp("updated_at")),
				rawIntentType == null ? null : InitialStockIntentType.valueOf(rawIntentType),
				rawIntentStatus == null ? null : InitialStockStatus.valueOf(rawIntentStatus),
				rs.getBigDecimal("initial_quantity"),
				rs.getObject("inventory_voucher_id", UUID.class),
				rs.getString("last_error"));
	}

	private static ProductSnapshot mapSnapshot(ResultSet rs, int rowNum) throws SQLException {
		return new ProductSnapshot(
				rs.getObject("product_id", UUID.class),
				rs.getObject("tenant_id", UUID.class),
				rs.getString("sku"),
				rs.getString("barcode"),
				rs.getString("product_name"),
				rs.getString("unit_code"),
				rs.getInt("quantity_scale"),
				rs.getBigDecimal("selling_price"),
				rs.getString("currency").trim(),
				ProductStatus.valueOf(rs.getString("status")),
				rs.getLong("version"),
				toInstant(rs.getTimestamp("price_updated_at")));
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}

	private record LockedProductRow(
			UUID productId,
			UUID tenantId,
			UUID categoryId,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			int quantityScale,
			BigDecimal sellingPrice,
			String currency,
			ProductStatus status,
			long version,
			Instant priceUpdatedAt) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record StoredProductOpResult(
			UUID resourceId,
			UUID productId,
			String resourceCode,
			String sku,
			String stockInRequestKey,
			ProductView snapshot) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ProductAuditSnapshot(
			UUID categoryId,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			int quantityScale,
			BigDecimal sellingPrice,
			String currency,
			ProductStatus status,
			long version) {

		static ProductAuditSnapshot from(ProductView v) {
			return new ProductAuditSnapshot(
					v.categoryId(), v.sku(), v.barcode(), v.productName(), v.unitCode(),
					v.quantityScale(), v.sellingPrice(), v.currency(), v.status(), v.version());
		}

		static ProductAuditSnapshot fromLocked(LockedProductRow r) {
			return new ProductAuditSnapshot(
					r.categoryId(), r.sku(), r.barcode(), r.productName(), r.unitCode(),
					r.quantityScale(), r.sellingPrice(), r.currency(), r.status(), r.version());
		}
	}
}
