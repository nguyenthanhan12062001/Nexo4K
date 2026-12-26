# Ghi chú Phát hành & Quy định — Nexo4K

> File này ghi lại các lưu ý liên quan đến chính sách Google Play, quyền truy cập, bản quyền mô hình AI và cấu hình build cần rà soát nếu sau này phát hành công khai (hiện tại app phục vụ mục đích cá nhân).

## 1. Quyền truy cập & Lưu trữ
- Hiện tại app dùng **Android Photo Picker** (`ActivityResultContracts.PickVisualMedia`) → **không** cần `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` hay `READ_EXTERNAL_STORAGE`.
- Khi thêm chức năng xuất ảnh/video thật: ưu tiên **`MediaStore`** thay vì xin quyền ghi bộ nhớ rộng (`MANAGE_EXTERNAL_STORAGE`).
- Khi thêm import mô hình từ máy: ưu tiên **SAF (Storage Access Framework)** và lưu file vào `filesDir/models` hoặc `getExternalFilesDir("models")`.
- Khi thêm chạy nền xuất video: khai báo `FOREGROUND_SERVICE` phù hợp (Android 14+) và xin runtime permission `POST_NOTIFICATIONS`.

## 2. Tải mô hình AI ngoài & Dynamic Code Loading
- Trên Google Play, **tuyệt đối không tải code thực thi động** (`.so`, `.dex`, `.jar`) từ Internet.
- Chỉ được tải **file trọng số dữ liệu mô hình** (`.mnn`, `.onnx`, `.param`, `.bin`, `.tflite`, `tokenizer`). Mọi thư viện native (`libMNN.so`, `libMNN_CL.so`, `libncnn.so`) phải đóng gói sẵn trong APK/AAB hoặc Play Feature Delivery.
- Nếu phát hành lên Play Store với dung lượng model lớn (DreamShaper ~1.2–2.0 GB), cân nhắc dùng **Play Asset Delivery (PAD)** thay vì tải trực tiếp từ link ngoài.

## 3. Bản quyền mô hình AI (License Audit trước khi phát hành)
- Kiểm tra giấy phép thương mại từng checkpoint/LoRA/model trước khi phân phối kèm app hoặc cung cấp link tải công khai:
  - `Real-ESRGAN` (BSD-3-Clause)
  - `Real-CUGAN` (MIT)
  - `CodeFormer` (S-Lab License — **lưu ý hạn chế thương mại**)
  - `RIFE` (MIT)
  - `DreamShaper` / `SD 1.5` (CreativeML OpenRAIL-M — đọc kỹ điều khoản tái phân phối & gắn nhãn nội dung AI nếu dùng công khai)
  - `Fantasy LoRA` bất kỳ (kiểm tra license của tác giả gốc trên Civitai/HuggingFace)

## 4. Cấu hình Android & Build
- `minSdk`: Đặc tả `Nexo4K` ghi `minSdk 33` (Android 13+). Hiện template giữ `minSdk = 24` để đảm bảo tương thích container build và máy phụ; cân nhắc nâng lên `33` nếu muốn dùng thẳng API mới (`LocaleManager`, `Ultra HDR`, `Media3`...).
- `ABI`: Hiện chưa khóa `abiFilters` khi chưa có C++/NDK. Khi thêm NDK (`MNN + OpenCL`), khóa `arm64-v8a` để giảm dung lượng APK.
- `libOpenCL.so` (Android 13+): Cần khai báo `<uses-native-library android:name="libOpenCL.so" android:required="false" />` trong `AndroidManifest.xml` khi tích hợp MNN OpenCL.
- `allowBackup`: Xem xét loại trừ thư mục `models/` lớn khỏi Auto Backup (`backup_rules.xml`, `data_extraction_rules.xml`) khi bắt đầu lưu model thật.

## 5. Tài sản hình ảnh mẫu
- Ảnh mẫu `img_sample_portrait`, `img_sample_landscape`, `img_sample_anime`, `img_welcome_bg` được tạo phục vụ UI preview/showcase; có thể thay bằng ảnh riêng bất kỳ lúc nào.
