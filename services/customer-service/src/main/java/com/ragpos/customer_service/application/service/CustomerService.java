package com.ragpos.customer_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.customer_service.adapter.out.persistence.entity.CustomerEntity;
import com.ragpos.customer_service.adapter.out.persistence.repository.CustomerRepository;
import com.ragpos.customer_service.application.port.in.CustomerUseCase;
import com.ragpos.customer_service.application.query.CustomerView;
import com.ragpos.customer_service.application.query.PageResult;
import com.ragpos.customer_service.domain.model.CustomerStatus;
import com.ragpos.customer_service.domain.service.PhoneNormalizer;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

@Service
public class CustomerService implements CustomerUseCase {

    private static final int MAX_PAGE_SIZE = 200;

    private final CustomerRepository customers;

    public CustomerService(CustomerRepository customers) {
        this.customers = customers;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CustomerView> search(UUID tenantId, String query, String phone, CustomerStatus status, int page, int size) {
        String term = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String exactPhone = PhoneNormalizer.normalize(phone);
        Specification<CustomerEntity> spec = (root, q, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (!term.isEmpty()) {
                String like = "%" + term + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("fullName")), like),
                        cb.like(root.get("phone"), "%" + term.replaceAll("[\\s().-]", "") + "%"),
                        cb.like(cb.lower(root.get("email")), like)));
            }
            if (exactPhone != null) predicates.add(cb.equal(root.get("phone"), exactPhone));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        int safeSize = size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        Page<CustomerEntity> result = customers.findAll(spec, PageRequest.of(Math.max(page, 0), safeSize, Sort.by("fullName").ascending()));
        return PageResult.from(result, CustomerService::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public CustomerView get(UUID tenantId, UUID customerId) {
        return toView(requireCustomer(tenantId, customerId));
    }

    @Override
    @Transactional
    public CustomerView create(UUID tenantId, UUID actorUserId, CreateCustomerCommand command) {
        String phone = PhoneNormalizer.normalize(command.phone());
        if (phone != null && customers.existsByTenantIdAndPhone(tenantId, phone)) {
            throw DomainException.conflict("PHONE_EXISTS", "Số điện thoại đã có trong danh sách khách hàng.");
        }
        CustomerEntity entity = new CustomerEntity();
        entity.setTenantId(tenantId);
        entity.setFullName(requireName(command.fullName()));
        entity.setPhone(phone);
        entity.setEmail(normalizeEmail(command.email()));
        entity.setAddress(blankToNull(command.address()));
        entity.setCreatedBy(actorUserId);
        return toView(customers.saveAndFlush(entity));
    }

    @Override
    @Transactional
    public CustomerView update(UUID tenantId, UUID customerId, UpdateCustomerCommand command) {
        CustomerEntity entity = requireCustomer(tenantId, customerId);
        if (command.fullName() != null) {
            entity.setFullName(requireName(command.fullName()));
        }
        if (command.phone() != null) {
            String phone = PhoneNormalizer.normalize(command.phone());
            if (phone != null && !Objects.equals(phone, entity.getPhone()) && customers.existsByTenantIdAndPhone(tenantId, phone)) {
                throw DomainException.conflict("PHONE_EXISTS", "Số điện thoại đã có trong danh sách khách hàng.");
            }
            entity.setPhone(phone);
        }
        if (command.email() != null) {
            entity.setEmail(normalizeEmail(command.email()));
        }
        if (command.address() != null) {
            entity.setAddress(blankToNull(command.address()));
        }
        if (command.status() != null) {
            entity.setStatus(command.status());
        }
        return toView(customers.saveAndFlush(entity));
    }

    private CustomerEntity requireCustomer(UUID tenantId, UUID customerId) {
        return customers.findByTenantIdAndCustomerId(tenantId, customerId)
                .orElseThrow(() -> DomainException.notFound("CUSTOMER_NOT_FOUND", "Không tìm thấy khách hàng."));
    }

    private static String requireName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) {
            throw DomainException.badRequest("CUSTOMER_NAME_REQUIRED", "Vui lòng nhập tên khách hàng.");
        }
        if (name.length() > 150) {
            throw DomainException.badRequest("CUSTOMER_NAME_TOO_LONG", "Tên khách hàng tối đa 150 ký tự.");
        }
        return name;
    }

    private static String normalizeEmail(String raw) {
        String email = blankToNull(raw);
        if (email == null) {
            return null;
        }
        email = email.toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw DomainException.badRequest("INVALID_EMAIL", "Email không hợp lệ.");
        }
        return email;
    }

    private static String blankToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() ? null : value;
    }

    static CustomerView toView(CustomerEntity c) {
        return new CustomerView(c.getCustomerId(), c.getFullName(), c.getPhone(), c.getEmail(), c.getAddress(),
                c.getStatus(), c.getCreatedAt(), c.getUpdatedAt());
    }
}
