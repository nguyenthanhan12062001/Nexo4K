# Nexo4K – Đặc tả giao diện

## Tổng quan và quy tắc

Xây dựng UI 8 màn hình cho Nexo4K, ứng dụng Android nâng cấp ảnh và video bằng AI chạy offline.

- Nền tảng: Android 13+ (minSdk 33).
- Công nghệ (đề xuất): Kotlin, Jetpack Compose, Material 3, Navigation Compose, ViewModel + StateFlow, DataStore.
- Phạm vi: UI và điều hướng. Phần xử lý AI đặt sau interface `ProcessingEngine`, dùng bản giả lập.
- Chuỗi hiển thị đặt trong `strings.xml`, có tiếng Việt và tiếng Anh.
- Không dùng mạng cho xử lý ảnh, video. Nút không có đặc tả thì để `TODO`, không tự thêm tính năng.
- Thanh trạng thái 9:41 trong mockup là của hệ thống, không vẽ lại.

## Design tokens

Mã màu ước lượng từ mockup; mặc định dùng theme tối.

| Token | Giá trị | Dùng cho |
| --- | --- | --- |
| background | #0B0B1E | Nền màn hình |
| surface | #17172F | Thẻ, dòng danh sách |
| primaryStart | #4F6BFF | Đầu gradient (trái) |
| primaryEnd | #A23BFF | Cuối gradient (phải) |
| outlineActive | #7B5CFF | Viền mục đang chọn |
| textPrimary | #FFFFFF | Tiêu đề, nội dung |
| textSecondary | #A9A9C4 | Ngày giờ, mô tả phụ |
| success | #22C55E | Bước đã xong |

- Bo góc: thẻ 12dp, nút 12dp, ô chọn 10dp.
- Khoảng cách: lề màn hình 16dp, giữa các khối 12dp, trong danh sách 8dp.
- Chữ: tiêu đề 18sp Bold, mục 14sp SemiBold, nội dung 14sp, phụ 12sp.
- Vùng chạm tối thiểu 48dp.
- Theme sáng chưa có mockup: suy ra từ Material 3 với cùng màu primary.

## Component và điều hướng

| Component | Mô tả |
| --- | --- |
| TopBar | Nút back trái, tiêu đề giữa, action phải (tùy chọn) |
| GradientButton | Rộng full, cao 48dp, gradient ngang, icon + chữ |
| SelectableTile | Icon/ảnh + nhãn; chọn 1; có viền sáng khi chọn |
| SettingRow | Icon trái, nhãn, giá trị (tùy chọn), mũi tên hoặc Switch |
| ProjectCard | Thumbnail vuông, tên, chip Ảnh/Video, thời gian, số file, menu ⋮ |
| BottomBar | Dự án, Studio Ảnh, Studio Video, Cài đặt |

```text
welcome (chỉ lần mở đầu) -> projects
BottomBar: projects | photo | video | settings
photo, video -> processing -> quay lại studio
settings -> general | models | about
```

BottomBar chỉ hiện ở màn Dự án theo mockup; các màn khác dùng nút back. Lối vào “Cài đặt chung” và “Giới thiệu” là giả định, vì mockup không thể hiện.

## Đặc tả màn hình

Thứ tự liệt kê trong mỗi màn là thứ tự từ trên xuống.

### 1. projects

1. Header: logo, “Nexo4K”, “Dự án của tôi”, icon tìm kiếm, chuông có chấm đỏ.
2. GradientButton “+ Tạo dự án mới”: mở lựa chọn Ảnh hoặc Video.
3. Tab lọc: Tất cả (n), Ảnh (n), Video (n); số đếm tính từ dữ liệu.
4. LazyColumn các ProjectCard; bấm thẻ mở studio tương ứng.
5. BottomBar.

### 2. photo

1. TopBar “Studio Ảnh”, action lưu.
2. Ảnh xem trước bo góc, nút “Trước” và “Sau” ở hai góc dưới.
3. “Loại nội dung” (chọn 1): Tự động (mặc định), Đời thường & Phong cảnh, Chân dung & Ảnh cũ, Anime & Game.
4. “Mức độ làm đẹp” (chọn 1): Tự nhiên, Đẹp hơn (mặc định), Tái tạo chi tiết.
5. SettingRow: AI nâng cao, HDR & Màu sắc, So sánh ảnh, Xuất ảnh.
6. GradientButton “Xử lý ảnh ngay”.

### 3. video

1. TopBar “Studio Video”, action cài đặt.
2. Trình phát 16:9, nút play, thanh tua, thời gian, fullscreen.
3. “Tính năng nâng cấp”, 3 Switch mặc định bật: Làm nét, khử sọc màu; Tăng HDR; Nội suy 30fps → 60fps.
4. SettingRow “Xuất HEVC 10-bit (giữ nguyên âm thanh)”.
5. GradientButton “Bắt đầu xử lý”.
6. “Trích khung hình”: thumbnail và nút “Lấy ảnh từ video”.

### 4. processing

1. Tiêu đề “Đang xử lý...”.
2. Vòng tiến trình có % ở giữa; “Thời gian còn lại: \~ hh:mm:ss”.
3. Các bước (chờ / đang chạy / xong): Làm nét ảnh, Khử nhiễu & tăng chi tiết, Xử lý HDR, Hoàn thiện.
4. Biểu đồ vùng màu tím theo thời gian thực.
5. 3 ô: RAM, Nhiệt độ, GPU; lấy từ thiết bị, ẩn theo cài đặt.
6. Nút “Hủy tác vụ”: hỏi xác nhận, hủy xong quay lại studio.

### 5. models

1. TopBar “Cài đặt”.
2. Thẻ “Quản lý mô hình AI”, “Dung lượng: đã dùng / tổng”.
3. SettingRow: Tải và nhập mô hình, Thay thế file thành phần, Xóa mô hình, Xóa GPU Cache. Hai thao tác xóa cần xác nhận.
4. Thẻ “Thông tin ứng dụng”: tên, phiên bản 1.0.0, tác giả; bấm mở about.

### 6. general

1. TopBar “Cài đặt”.
2. Giao diện: Sáng, Tối (mặc định), Hệ thống.
3. Ngôn ngữ: Tiếng Việt (mặc định), English, Hệ thống.
4. Hiệu năng: Backend GPU; Kích thước tile (mặc định 512).
5. Switch “Hiển thị thông số hệ thống khi xử lý” (mặc định bật).
6. “Khôi phục cài đặt mặc định”, cần xác nhận.

### 7. about

Căn giữa: logo, “Nexo4K”, “Nâng Cấp Ảnh & Video AI (Offline)”, slogan. Tiếp theo: Tác giả Nguyen Thanh An, Phiên bản 1.0.0, Android 13+, link “Giấy phép nguồn mở” và “Thư viện sử dụng”. Cuối màn là chữ viết tay màu vàng: “Cùng Nexo4K, lưu giữ những khoảnh khắc đẹp nhất!”.

### 8. welcome

Nền phong cảnh hoàng hôn tím, hồ, tháp cổ, hoa anh đào (asset riêng). Căn giữa: logo, tên, mô tả “Làm đẹp hình ảnh, nâng tầm video. Hoàn toàn offline, nhanh chóng, mạnh mẽ!”. Gần đáy: nút “Bắt đầu ngay →”.

## Dữ liệu và nghiệm thu

```kotlin
enum class MediaType { PHOTO, VIDEO }
data class Project(val id: String, val name: String, val type: MediaType,
    val createdAt: Long, val fileCount: Int, val thumbnailUri: String?)
enum class StepStatus { PENDING, RUNNING, DONE }
data class Step(val label: String, val status: StepStatus)
data class ProcessingState(val progress: Float, val etaSeconds: Int?, val steps: List<Step>)
interface ProcessingEngine {
    fun process(projectId: String): Flow<ProcessingState>
}
```

Hủy tác vụ bằng cách hủy coroutine đang thu `Flow`.

- [ ] Đủ 8 màn, điều hướng đúng sơ đồ.
- [ ] Màn welcome chỉ hiện lần đầu.
- [ ] Lựa chọn và cài đặt được giữ khi mở lại app.
- [ ] Có trạng thái trống, đang tải và lỗi cho danh sách dự án và xử lý.
- [ ] Không tràn chữ trên màn rộng 360dp, cả tiếng Việt và tiếng Anh.
- [ ] Mỗi màn có `@Preview` với dữ liệu giả.
