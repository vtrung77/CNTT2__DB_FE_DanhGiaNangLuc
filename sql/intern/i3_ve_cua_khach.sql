-- I3. Vé đã xác nhận của khách an.nguyen@example.com (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
SELECT b.booking_id, b.quantity, b.total_amount, m.title, s.start_time 
FROM bookings b 
JOIN showtimes s ON b.showtimes_id = s.id
JOIN customers c ON b.customer_id = c.id
JOIN movies m ON s.movie_id = m.id
WHERE c.email = 'an.nguyen@example.com' AND b.status = 'CONFIRMED';
ODER BY s.start_time ASC;