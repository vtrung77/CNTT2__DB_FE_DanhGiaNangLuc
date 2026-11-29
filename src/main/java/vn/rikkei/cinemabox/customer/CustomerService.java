package vn.rikkei.cinemabox.customer;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.cinemabox.common.BadRequestException;
import vn.rikkei.cinemabox.common.ConflictException;
import vn.rikkei.cinemabox.common.PageResponse;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;

import java.time.LocalDateTime;

@Service
public class CustomerService {

    private final CustomerRepository customerRepository;

    public CustomerService(CustomerRepository customerRepository) {
        this.customerRepository = customerRepository;
    }

    @Transactional
    public CustomerResponse create(CreateCustomerRequest req) {
        String normalizedEmail = req.email().trim();
        if (customerRepository.existsByEmail(normalizedEmail)) {
            throw new ConflictException("Email đã tồn tại: " + normalizedEmail);
        }

        Customer customer = new Customer();
        customer.setFullName(req.fullName().trim());
        customer.setEmail(normalizedEmail);
        customer.setPhone(req.phone());

        String level = (req.memberLevel() == null) ? "STANDARD" : req.memberLevel();
        customer.setMemberLevel(level);

        if (customer.getCreatedAt() == null) {
            customer.setCreatedAt(LocalDateTime.now());
        }

        Customer saved = customerRepository.save(customer);
        return CustomerResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public CustomerResponse getById(Long id) {
        Customer customer = customerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy khách hàng id=" + id));
        return CustomerResponse.from(customer);
    }

    @Transactional(readOnly = true)
    public PageResponse<CustomerResponse> list(int page, int size) {
        if (page < 0) {
            throw new BadRequestException("Tham số page phải >= 0");
        }
        if (size < 1 || size > 50) {
            throw new BadRequestException("Tham số size phải từ 1 đến 50");
        }

        Page<CustomerResponse> result = customerRepository
                .findAll(PageRequest.of(page, size, Sort.by("id").ascending()))
                .map(CustomerResponse::from);

        return PageResponse.from(result);
    }
}