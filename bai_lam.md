# Bài làm CinemaBox – Database + Backend

Họ tên:
Mã sinh viên:
Lớp:

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/showtimes/{id}
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

- **Giải pháp lựa chọn:** Sử dụng khóa bi quan (Pessimistic Locking) với `@Lock(LockModeType.PESSIMISTIC_WRITE)` trên phương thức truy vấn `findByIdWithLock(Long id)` trong `ShowtimeRepository`.
- **Vì sao chọn:** Trong hệ thống rạp chiếu phim vào giờ cao điểm, các giao dịch đặt vé tập trung cao độ vào cùng một suất chiếu. Khóa bi quan được chuyển thành câu lệnh `SELECT ... FOR UPDATE` ở tầng CSDL, khóa dòng suất chiếu ngay từ thời điểm đọc dữ liệu và chỉ nhả khóa khi giao dịch kết thúc (commit hoặc rollback). Cơ chế này đảm bảo việc đọc và trừ `available_seats` giữa các giao dịch trên cùng một suất chiếu diễn ra tuần tự, loại bỏ hoàn toàn hiện tượng race condition (lost update), đồng thời các suất chiếu khác vẫn chạy song song không bị ảnh hưởng. Ngoài ra, việc bổ sung ràng buộc `CHECK (available_seats >= 0)` trong `schema.sql` tạo thêm tầng bảo vệ phòng thủ chiều sâu (defense-in-depth) ở mức CSDL.
- **Cách kiểm chứng:** Viết test đồng thời `dongThoi_nhieuLuongDatVeCungMotSuat_khongBanVuotGhe` trong `BookingTest` sử dụng `ExecutorService` và `CountDownLatch` bắn đồng thời 15 luồng vào 1 suất chiếu chỉ còn 8 ghế. Kết quả: chính xác 8 luồng thành công (HTTP 201), 7 luồng nhận lỗi `409 NOT_ENOUGH_SEATS`, số ghế còn lại của suất chiếu là 0, không có vé nào bị bán vượt.

### Cách bạn hoàn tác khi thanh toán lỗi

- Toàn bộ nghiệp vụ đặt vé trong `BookingService.createBooking` được đánh dấu `@Transactional`.
- Khi gọi `paymentGateway.charge(customerId, totalAmount)`, nếu cổng thanh toán từ chối giao dịch do vượt hạn mức (> 1.000.000đ) hoặc lý do khác, ngoại lệ `PaymentFailedException` được ném ra.
- Do `PaymentFailedException` kế thừa `RuntimeException`, Spring Transaction Manager tự động rollback toàn bộ giao dịch: việc trừ `available_seats` của `Showtime` được hoàn tác về số ghế ban đầu trong CSDL và không có bản ghi `Booking` nào được lưu.
- Ngoại lệ được chặn tại `GlobalExceptionHandler`, chuyển đổi thành response HTTP `402 Payment Required` với mã lỗi `"PAYMENT_FAILED"` theo cấu trúc `ApiError`.
- **Kiểm chứng:** Kiểm chứng qua test `datVe_thanhToanBiTuChoi_hoanTacDuLieu` và test đồng thời `dongThoi_lanThanhToanLoi_duLieuChinhXac`: số ghế được bảo toàn nguyên vẹn và số lượng bản ghi `Booking` trong CSDL không tăng lên.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

**1. Lớp test `vn.rikkei.cinemabox.BookingConcurrencyTest` (Kiểm thử tự động các tình huống khó của API đặt vé và hủy vé theo yêu cầu đề bài):**
- `testRollbackKhiThanhToanLoi`: Tạo suất chiếu giá 150.000đ, đặt 8 vé (1.200.000đ > 1.000.000đ) khiến FakePaymentGateway từ chối, trả về HTTP 402 `PAYMENT_FAILED`, kiểm chứng số ghế ban đầu giữ nguyên và không có bản ghi `Booking` mới nào được tạo.
- `testDatVeDongThoiCungMotSuatChieu`: Chuẩn bị suất chiếu có đúng 10 ghế trống, bắn đồng thời 25 luồng gọi `POST /api/bookings` với quantity = 1. Kiểm chứng đúng 10 request trả về 201, 15 request trả về 409 `NOT_ENOUGH_SEATS`, 0 lỗi 500, và số ghế còn lại trong DB bằng 0.
- `testDatVeDongThoiXenKeThanhToanLoiVaHopLe`: Suất chiếu 200.000đ, 10 ghế trống. Bắn đồng thời luồng quantity = 6 (1.200.000đ -> 402) xen kẽ luồng quantity = 2 (400.000đ -> 201). Kiểm chứng: ghế ban đầu == ghế còn lại + tổng quantity các vé CONFIRMED trong DB, và mọi vé CONFIRMED đều có `paymentRef`.
- `testHuyVe`: Tạo 1 vé CONFIRMED (quantity = 3), hủy vé lần 1 thành công (HTTP 200, status CANCELLED, hoàn lại 3 ghế); hủy lại chính vé đó lần 2 trả về HTTP 409 `INVALID_STATE`.

**2. Lớp test `vn.rikkei.cinemabox.BookingTest` (Kiểm thử chức năng tổng hợp và các trường hợp biên):**
- `datVe_thanhCong_khachStandard`: Đặt vé hợp lệ cho khách STANDARD, trừ đúng số ghế, tính đúng tổng tiền, sinh `paymentRef`, lưu trạng thái `CONFIRMED`, trả về HTTP 201.
- `datVe_thanhCong_khachGoldGiam10PhanTram`: Khách GOLD được giảm giá 10% tổng tiền, làm tròn xuống số nguyên tới đồng.
- `datVe_duLieuKhongHopLe_traVe400VaDetails`: Request body thiếu trường hoặc `quantity` ngoài khoảng 1..10, trả về HTTP 400 `VALIDATION_FAILED` kèm mảng `details`.
- `datVe_khongTonTai_traVe404`: Khách hàng hoặc suất chiếu không tồn tại, trả về HTTP 404 `NOT_FOUND`.
- `datVe_khongDuGhe_traVe409NotEnoughSeats`: Suất chiếu không đủ số ghế yêu cầu, ném `NotEnoughSeatsException`, trả về HTTP 409 `NOT_ENOUGH_SEATS`, không thay đổi dữ liệu.
- `datVe_thanhToanBiTuChoi_hoanTacDuLieu`: Tổng tiền > 1.000.000đ khiến cổng thanh toán ném `PaymentFailedException`, transaction rollback hoàn toàn (số ghế giữ nguyên, không lưu booking), trả về HTTP 402 `PAYMENT_FAILED`.
- `huyVe_thanhCong_traLaiGhe`: Hủy vé CONFIRMED thành công, trả lại số ghế vào suất chiếu, chuyển trạng thái vé sang `CANCELLED`, trả về HTTP 200.
- `huyVe_saiTrangThai_traVe409InvalidState`: Hủy vé đã CANCELLED (hoặc trạng thái khác CONFIRMED), ném `InvalidStateException`, trả về HTTP 409 `INVALID_STATE`.
- `huyVe_khongTonTai_traVe404`: Hủy vé với id không tồn tại trong hệ thống, trả về HTTP 404 `NOT_FOUND`.
- `dongThoi_nhieuLuongDatVeCungMotSuat_khongBanVuotGhe`: Nhiều luồng đồng thời đặt vé vào 1 suất chiếu, kiểm chứng khóa bi quan chống bán vượt ghế thành công.
- `dongThoi_lanThanhToanLoi_duLieuChinhXac`: Nhiều luồng đồng thời đặt vé kết hợp luồng thanh toán lỗi, kiểm chứng tính đúng đắn và độc lập của transaction rollback và commit.
- `csdl_chanSoGheAm_bangCheckConstraint`: Kiểm chứng ràng buộc `CHECK (available_seats >= 0)` trên bảng `showtimes` tự động chặn cập nhật số ghế âm.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Cách chống bán vượt số ghế hiệu quả trong Spring Boot 3.3 khi có hàng trăm request đồng thời vào cùng một suất chiếu? | AI gợi ý 2 cách: Khóa lạc quan (@Version) và Khóa bi quan (@Lock(LockModeType.PESSIMISTIC_WRITE)). AI phân tích rằng với suất chiếu hot, tỷ lệ xung đột rất cao, khóa lạc quan sẽ gây ra nhiều OptimisticLockException và phải retry phức tạp, trong khi khóa bi quan tuần tự hóa ở DB tốt hơn. | **Giữ**: Chọn khóa bi quan trên phương thức tìm suất chiếu theo ID, kết hợp với ràng buộc CHECK ở CSDL. Kiểm chứng bằng test đa luồng `dongThoi_nhieuLuongDatVeCungMotSuat_khongBanVuotGhe`. |
| 2 | Cách xử lý hoàn tác giao dịch khi cổng thanh toán PaymentGateway ném PaymentFailedException? | AI giải thích do `PaymentFailedException` là unchecked exception (`RuntimeException`), khi được ném ra trong phương thức có `@Transactional`, Spring tự động rollback toàn bộ các thao tác CSDL trước đó. Cần cấu hình thêm `GlobalExceptionHandler` để bắt ngoại lệ này và trả về HTTP 402. | **Giữ**: Áp dụng `@Transactional` trên `createBooking` và thêm handler bắt `PaymentFailedException` trong `GlobalExceptionHandler` trả về HTTP 402 `PAYMENT_FAILED`. Kiểm chứng qua test `datVe_thanhToanBiTuChoi_hoanTacDuLieu`. |
| 3 | Cấu trúc DTO cho CreateBookingRequest và BookingResponse cần lưu ý những gì? | AI gợi ý tạo Java Record cho cả request và response DTO, áp dụng Bean Validation (`@NotNull`, `@Min(1)`, `@Max(10)`) cho request và định dạng `createdAt` dạng ISO-8601 không trả về Entity. | **Giữ và sửa**: Giữ cấu trúc Java Record cho DTO; điều chỉnh tên trường khớp 100% với yêu cầu đề bài (`customerId`, `showtimeId`, `quantity`, `totalAmount`, `status`, `paymentRef`, `createdAt`). Kiểm chứng qua MockMvc test. |
