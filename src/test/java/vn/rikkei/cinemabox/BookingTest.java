package vn.rikkei.cinemabox;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.booking.BookingResponse;
import vn.rikkei.cinemabox.booking.BookingService;
import vn.rikkei.cinemabox.booking.CreateBookingRequest;
import vn.rikkei.cinemabox.common.InvalidStateException;
import vn.rikkei.cinemabox.common.NotEnoughSeatsException;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest
@AutoConfigureMockMvc
class BookingTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private BookingService bookingService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Đặt vé hợp lệ với khách STANDARD: trừ ghế, tính đúng tiền, trạng thái CONFIRMED và có paymentRef")
    void datVe_thanhCong_khachStandard() throws Exception {
        // Customer 2: STANDARD, Showtime 6: price 110000, availableSeats ban đầu
        Showtime before = showtimeRepository.findById(6L).orElseThrow();
        int initialSeats = before.getAvailableSeats();

        String body = """
                {
                    "customerId": 2,
                    "showtimeId": 6,
                    "quantity": 2
                }
                """;

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.customerId").value(2))
                .andExpect(jsonPath("$.showtimeId").value(6))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.totalAmount").value(220000))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef").value(containsString("PAY-")))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        Showtime after = showtimeRepository.findById(6L).orElseThrow();
        assertEquals(initialSeats - 2, after.getAvailableSeats());
    }

    @Test
    @DisplayName("Đặt vé với khách GOLD: giảm giá 10% làm tròn xuống số nguyên tới đồng")
    void datVe_thanhCong_khachGoldGiam10PhanTram() throws Exception {
        // Customer 1: GOLD. Showtime 4: price 120000, quantity 1 -> 120000 * 0.9 = 108000
        String body = """
                {
                    "customerId": 1,
                    "showtimeId": 4,
                    "quantity": 1
                }
                """;

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value(1))
                .andExpect(jsonPath("$.showtimeId").value(4))
                .andExpect(jsonPath("$.totalAmount").value(108000))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    @DisplayName("Dữ liệu đặt vé không hợp lệ trả về 400 VALIDATION_FAILED kèm details")
    void datVe_duLieuKhongHopLe_traVe400VaDetails() throws Exception {
        String body = """
                {
                    "customerId": null,
                    "showtimeId": null,
                    "quantity": 15
                }
                """;

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details").isArray());
    }

    @Test
    @DisplayName("Đặt vé khi khách hàng hoặc suất chiếu không tồn tại trả về 404 NOT_FOUND")
    void datVe_khongTonTai_traVe404() throws Exception {
        // Khách không tồn tại
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "customerId": 99999,
                                    "showtimeId": 1,
                                    "quantity": 1
                                }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Suất chiếu không tồn tại
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "customerId": 1,
                                    "showtimeId": 99999,
                                    "quantity": 1
                                }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("Đặt vé vượt quá số ghế còn lại trả về 409 NOT_ENOUGH_SEATS và không đổi dữ liệu")
    void datVe_khongDuGhe_traVe409NotEnoughSeats() throws Exception {
        // Showtime 10: available_seats = 0
        Showtime before = showtimeRepository.findById(10L).orElseThrow();
        assertEquals(0, before.getAvailableSeats());

        long bookingCountBefore = bookingRepository.count();

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "customerId": 1,
                                    "showtimeId": 10,
                                    "quantity": 1
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));

        Showtime after = showtimeRepository.findById(10L).orElseThrow();
        assertEquals(0, after.getAvailableSeats());
        assertEquals(bookingCountBefore, bookingRepository.count());
    }

    @Test
    @DisplayName("Thanh toán bị từ chối: hoàn tác toàn bộ dữ liệu, ghế không đổi, không lưu vé, trả về 402 PAYMENT_FAILED")
    void datVe_thanhToanBiTuChoi_hoanTacDuLieu() throws Exception {
        // Showtime 2: price 100000, quantity 11 -> vượt hạn mức FakePaymentGateway (> 1.000.000đ)
        // Nhưng quantity max là 10, nên 10 * 100000 = 1000000 (đúng bằng hạn mức).
        // Hãy dùng Showtime 11: price = 130000. Với quantity = 8 -> 130000 * 8 = 1040000 > 1.000.000đ!
        Showtime before = showtimeRepository.findById(11L).orElseThrow();
        int initialSeats = before.getAvailableSeats();
        long bookingCountBefore = bookingRepository.count();

        String body = """
                {
                    "customerId": 2,
                    "showtimeId": 11,
                    "quantity": 8
                }
                """;

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.status").value(402))
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        Showtime after = showtimeRepository.findById(11L).orElseThrow();
        assertEquals(initialSeats, after.getAvailableSeats(), "Số ghế phải được hoàn tác nguyên vẹn");
        assertEquals(bookingCountBefore, bookingRepository.count(), "Không được lưu vé mới khi thanh toán thất bại");
    }

    @Test
    @DisplayName("Hủy vé hợp lệ: trả lại số ghế, chuyển trạng thái CANCELLED, trả về 200")
    void huyVe_thanhCong_traLaiGhe() throws Exception {
        // Tạo trước 1 vé hợp lệ
        BookingResponse created = bookingService.createBooking(new CreateBookingRequest(1L, 3L, 2));
        assertEquals("CONFIRMED", created.status());

        Showtime showtimeBeforeCancel = showtimeRepository.findById(3L).orElseThrow();
        int seatsBeforeCancel = showtimeBeforeCancel.getAvailableSeats();

        mvc.perform(post("/api/bookings/" + created.id() + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(created.id()))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.paymentRef").value(created.paymentRef()));

        Showtime showtimeAfterCancel = showtimeRepository.findById(3L).orElseThrow();
        assertEquals(seatsBeforeCancel + 2, showtimeAfterCancel.getAvailableSeats());

        Booking inDb = bookingRepository.findById(created.id()).orElseThrow();
        assertEquals("CANCELLED", inDb.getStatus());
    }

    @Test
    @DisplayName("Hủy vé khi vé không ở trạng thái CONFIRMED trả về 409 INVALID_STATE")
    void huyVe_saiTrangThai_traVe409InvalidState() throws Exception {
        // Booking 3 trong data.sql có status là CANCELLED
        mvc.perform(post("/api/bookings/3/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
    }

    @Test
    @DisplayName("Hủy vé không tồn tại trả về 404 NOT_FOUND")
    void huyVe_khongTonTai_traVe404() throws Exception {
        mvc.perform(post("/api/bookings/99999/cancel"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("Đồng thời: nhiều luồng cùng đặt vé một suất chiếu không bao giờ bán vượt ghế (Pessimistic Lock)")
    void dongThoi_nhieuLuongDatVeCungMotSuat_khongBanVuotGhe() throws Exception {
        // Showtime 7: available_seats = 8
        Showtime showtime = showtimeRepository.findById(7L).orElseThrow();
        int initialSeats = showtime.getAvailableSeats();

        int threadCount = 15;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger notEnoughSeatsCount = new AtomicInteger(0);
        AtomicInteger otherErrorCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    BookingResponse res = bookingService.createBooking(new CreateBookingRequest(2L, 7L, 1));
                    if ("CONFIRMED".equals(res.status())) {
                        successCount.incrementAndGet();
                    }
                } catch (NotEnoughSeatsException e) {
                    notEnoughSeatsCount.incrementAndGet();
                } catch (Exception e) {
                    otherErrorCount.incrementAndGet();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        // Bắn đồng loạt
        startLatch.countDown();
        boolean completed = endLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertTrue(completed, "Tất cả các luồng phải hoàn thành trong thời gian quy định");
        assertEquals(0, otherErrorCount.get(), "Không được có lỗi không mong muốn");
        assertEquals(initialSeats, successCount.get(), "Số vé đặt thành công phải đúng bằng số ghế ban đầu");
        assertEquals(threadCount - initialSeats, notEnoughSeatsCount.get(), "Các luồng còn lại phải bị từ chối do hết ghế");

        Showtime finalShowtime = showtimeRepository.findById(7L).orElseThrow();
        assertEquals(0, finalShowtime.getAvailableSeats(), "Số ghế còn lại sau khi bán hết phải đúng bằng 0");
    }

    @Test
    @DisplayName("Đồng thời lẫn thanh toán lỗi: số ghế và dữ liệu vẫn hoàn toàn chính xác")
    void dongThoi_lanThanhToanLoi_duLieuChinhXac() throws Exception {
        // Showtime 8: price = 85000, initial available_seats = 70.
        // Luồng 1..10: đặt 1 vé (85000đ, thanh toán thành công).
        // Luồng 11..15: đặt 10 vé, khách STANDARD -> 85000 * 10 = 850000 <= 1.000.000 (vẫn thành công).
        // Để gây lỗi thanh toán: đặt 10 vé với Showtime có price > 100.000đ, ví dụ Showtime 1 (price = 120.000đ)
        Showtime showtime = showtimeRepository.findById(1L).orElseThrow();
        int initialSeats = showtime.getAvailableSeats();

        int validThreads = 5;      // Đặt 1 vé: 120.000đ -> thành công
        int failingThreads = 5;    // Đặt 10 vé: 1.200.000đ -> vượt 1.000.000đ -> thanh toán lỗi
        int totalThreads = validThreads + failingThreads;

        ExecutorService executor = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(totalThreads);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger paymentFailedCount = new AtomicInteger(0);

        for (int i = 0; i < validThreads; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    BookingResponse res = bookingService.createBooking(new CreateBookingRequest(2L, 1L, 1));
                    if ("CONFIRMED".equals(res.status())) {
                        successCount.incrementAndGet();
                    }
                } catch (Exception e) {
                    // ghi nhận lỗi nếu có
                } finally {
                    endLatch.countDown();
                }
            });
        }

        for (int i = 0; i < failingThreads; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    bookingService.createBooking(new CreateBookingRequest(2L, 1L, 10));
                } catch (vn.rikkei.cinemabox.payment.PaymentFailedException e) {
                    paymentFailedCount.incrementAndGet();
                } catch (Exception e) {
                    // ghi nhận
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean completed = endLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertTrue(completed);
        assertEquals(validThreads, successCount.get());
        assertEquals(failingThreads, paymentFailedCount.get());

        Showtime finalShowtime = showtimeRepository.findById(1L).orElseThrow();
        // Ban đầu trừ đi các vé thành công, các vé fail không được trừ ghế!
        assertEquals(initialSeats - validThreads * 1, finalShowtime.getAvailableSeats());
    }

    @Test
    @DisplayName("Cơ sở dữ liệu tự chặn số ghế âm bằng ràng buộc CHECK (available_seats >= 0)")
    void csdl_chanSoGheAm_bangCheckConstraint() {
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = 1")
        );
    }
}
