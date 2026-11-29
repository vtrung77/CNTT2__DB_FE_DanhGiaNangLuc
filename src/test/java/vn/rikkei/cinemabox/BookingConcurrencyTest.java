package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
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
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest
@AutoConfigureMockMvc
class BookingConcurrencyTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    private Showtime createShowtime(long price, int availableSeats) {
        Showtime showtime = new Showtime();
        showtime.setMovie(movieRepository.findById(1L).orElseThrow());
        showtime.setRoom(roomRepository.findById(1L).orElseThrow());
        showtime.setStartTime(LocalDateTime.now().plusDays(3));
        showtime.setPrice(price);
        showtime.setAvailableSeats(availableSeats);
        return showtimeRepository.save(showtime);
    }

    @Test
    @DisplayName("1. Test Rollback khi thanh toán lỗi (402 PAYMENT_FAILED): ghế không đổi, không lưu vé")
    void testRollbackKhiThanhToanLoi() throws Exception {
        // Chuẩn bị suất chiếu có giá vé 150.000đ, 20 ghế trống
        Showtime showtime = createShowtime(150_000L, 20);
        int initialSeats = showtime.getAvailableSeats();
        long initialBookingCount = bookingRepository.count();

        // Customer 2 (STANDARD), quantity = 8 -> 150.000 * 8 = 1.200.000đ > 1.000.000đ (vượt hạn mức FakePaymentGateway)
        String body = String.format("""
                {
                    "customerId": 2,
                    "showtimeId": %d,
                    "quantity": 8
                }
                """, showtime.getId());

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.status").value(402))
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertEquals(initialSeats, after.getAvailableSeats(), "availableSeats phải giữ nguyên như ban đầu");
        assertEquals(initialBookingCount, bookingRepository.count(), "Không có bản ghi Booking mới nào được lưu trong DB");
    }

    @Test
    @DisplayName("2. Test đặt vé đồng thời cùng một suất chiếu: 25 luồng tranh 10 ghế -> 10 vé 201, 15 lỗi 409, 0 ghế còn lại")
    void testDatVeDongThoiCungMotSuatChieu() throws Exception {
        // Chuẩn bị 1 suất chiếu có đúng 10 ghế trống (giá vé thấp 50.000đ để tổng tiền <= 1.000.000đ)
        Showtime showtime = createShowtime(50_000L, 10);

        int threadCount = 25;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threadCount);

        AtomicInteger success201 = new AtomicInteger(0);
        AtomicInteger conflict409 = new AtomicInteger(0);
        AtomicInteger error500 = new AtomicInteger(0);
        AtomicInteger otherStatus = new AtomicInteger(0);

        String body = String.format("""
                {
                    "customerId": 2,
                    "showtimeId": %d,
                    "quantity": 1
                }
                """, showtime.getId());

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    MvcResult res = mvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                            .andReturn();
                    int code = res.getResponse().getStatus();
                    if (code == 201) {
                        success201.incrementAndGet();
                    } else if (code == 409) {
                        conflict409.incrementAndGet();
                        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
                        assertEquals("NOT_ENOUGH_SEATS", json.path("error").asText());
                    } else if (code == 500) {
                        error500.incrementAndGet();
                    } else {
                        otherStatus.incrementAndGet();
                    }
                } catch (Exception e) {
                    error500.incrementAndGet();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        // Bắn đồng loạt
        startLatch.countDown();
        boolean completed = endLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertTrue(completed, "Tất cả 25 luồng phải hoàn thành trong 30 giây");
        assertEquals(0, error500.get(), "Không được phát sinh lỗi 500");
        assertEquals(0, otherStatus.get(), "Không được phát sinh mã trạng thái HTTP khác");
        assertEquals(10, success201.get(), "Đúng 10 request trả về HTTP 201");
        assertEquals(15, conflict409.get(), "Đúng 15 request trả về HTTP 409 NOT_ENOUGH_SEATS");

        Showtime finalShowtime = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertEquals(0, finalShowtime.getAvailableSeats(), "availableSeats cuối cùng trong DB phải đúng bằng 0");
    }

    @Test
    @DisplayName("3. Test đặt vé đồng thời xen kẽ request từ chối thanh toán (402) và hợp lệ (201): dữ liệu ghế và paymentRef chính xác")
    void testDatVeDongThoiXenKeThanhToanLoiVaHopLe() throws Exception {
        // Chuẩn bị suất chiếu có giá 200.000đ và 10 ghế trống
        Showtime showtime = createShowtime(200_000L, 10);
        int initialSeats = showtime.getAvailableSeats();

        // 5 luồng đặt quantity = 6 (1.200.000đ -> ném PaymentFailedException -> 402)
        // 5 luồng đặt quantity = 2 (400.000đ -> thanh toán thành công -> 201)
        int failingCount = 5;
        int validCount = 5;
        int totalThreads = failingCount + validCount;

        ExecutorService executor = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(totalThreads);

        AtomicInteger count201 = new AtomicInteger(0);
        AtomicInteger count402 = new AtomicInteger(0);
        AtomicInteger count409 = new AtomicInteger(0);
        AtomicInteger error500 = new AtomicInteger(0);

        String bodyFailing = String.format("""
                {
                    "customerId": 2,
                    "showtimeId": %d,
                    "quantity": 6
                }
                """, showtime.getId());

        String bodyValid = String.format("""
                {
                    "customerId": 2,
                    "showtimeId": %d,
                    "quantity": 2
                }
                """, showtime.getId());

        for (int i = 0; i < failingCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    MvcResult res = mvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(bodyFailing))
                            .andReturn();
                    int code = res.getResponse().getStatus();
                    if (code == 402) {
                        count402.incrementAndGet();
                    } else if (code == 409) {
                        count409.incrementAndGet();
                    } else if (code == 500) {
                        error500.incrementAndGet();
                    }
                } catch (Exception e) {
                    error500.incrementAndGet();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        for (int i = 0; i < validCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    MvcResult res = mvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(bodyValid))
                            .andReturn();
                    int code = res.getResponse().getStatus();
                    if (code == 201) {
                        count201.incrementAndGet();
                    } else if (code == 409) {
                        count409.incrementAndGet();
                    } else if (code == 500) {
                        error500.incrementAndGet();
                    }
                } catch (Exception e) {
                    error500.incrementAndGet();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean completed = endLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertTrue(completed, "Tất cả các luồng phải hoàn thành trong 30 giây");
        assertEquals(0, error500.get(), "Không được có lỗi 500");
        assertTrue(count402.get() > 0, "Phải có request bị từ chối thanh toán 402");
        assertTrue(count201.get() > 0, "Phải có request đặt vé thành công 201");

        Showtime finalShowtime = showtimeRepository.findById(showtime.getId()).orElseThrow();
        List<Booking> bookings = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(showtime.getId()))
                .toList();

        int totalConfirmedQuantity = bookings.stream()
                .filter(b -> "CONFIRMED".equals(b.getStatus()))
                .mapToInt(Booking::getQuantity)
                .sum();

        assertEquals(initialSeats, finalShowtime.getAvailableSeats() + totalConfirmedQuantity,
                "Ghế ban đầu phải bằng ghế còn lại cộng tổng quantity các vé CONFIRMED");

        for (Booking b : bookings) {
            if ("CONFIRMED".equals(b.getStatus())) {
                assertNotNull(b.getPaymentRef(), "Vé CONFIRMED phải có paymentRef");
                assertFalse(b.getPaymentRef().isBlank(), "paymentRef của vé CONFIRMED không được để trống");
            }
        }
    }

    @Test
    @DisplayName("4. Test hủy vé: hủy vé CONFIRMED trả về 200 hoàn lại ghế, hủy lại lần 2 trả về 409 INVALID_STATE")
    void testHuyVe() throws Exception {
        // Chuẩn bị suất chiếu có giá 100.000đ, 10 ghế trống
        Showtime showtime = createShowtime(100_000L, 10);
        int seatsBeforeBooking = showtime.getAvailableSeats();

        // 1. Tạo 1 vé CONFIRMED với quantity = 3
        String createBody = String.format("""
                {
                    "customerId": 2,
                    "showtimeId": %d,
                    "quantity": 3
                }
                """, showtime.getId());

        MvcResult createRes = mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode createJson = objectMapper.readTree(createRes.getResponse().getContentAsString());
        long bookingId = createJson.get("id").asLong();

        Showtime seatsAfterBooking = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertEquals(seatsBeforeBooking - 3, seatsAfterBooking.getAvailableSeats(), "Sau khi đặt, ghế phải giảm đi 3");

        // 2. Hủy vé lần 1: thành công trả về 200, status CANCELLED, hoàn lại 3 ghế
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.paymentRef").isNotEmpty());

        Showtime seatsAfterCancel = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertEquals(seatsBeforeBooking, seatsAfterCancel.getAvailableSeats(), "Ghế phải được hoàn trả lại đúng bằng ban đầu");

        Booking inDb = bookingRepository.findById(bookingId).orElseThrow();
        assertEquals("CANCELLED", inDb.getStatus(), "Trạng thái trong DB phải là CANCELLED");

        // 3. Hủy lại chính vé đó lần 2: trả về 409 INVALID_STATE
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
    }
}
