# Changelog — Nexo4K

> Tự động sinh bởi `./gradlew generateChangelog` từ `version.json` và lịch sử Git (`2026-12-26T15:35:10.761674483Z`).
> Stable và Beta được tách biệt hoàn toàn.

---

# Kênh Stable

## 1.1.1 (code 5) — STABLE [released]
- **Ngày phát hành:** 2026-12-27 · **Tag:** `v1.1.1` · **Commit:** `untagged` · **Min supported code:** 1

### Tiếng Việt
- Khắc phục lỗi crash SIGSEGV (fault addr 0x0, pc = 0x0) sau log Initializing backend: Vulkan0 trên Adreno 642L bằng cách vá idempotent VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device) ngay sau createDevice trong CMakeLists.txt.
- Bổ sung resolve qua instance dispatcher cho cả 3 hàm Vulkan 1.1 (vkGetPhysicalDeviceFeatures2, vkGetPhysicalDeviceProperties2, vkGetPhysicalDeviceMemoryProperties2) và thêm nhánh fallback cho ctx->device.lock()->device.
- Thêm tệp .env.example tối thiểu cho Secrets Gradle Plugin để tránh lỗi cấu hình dự án :app.

### English
- Fixed native SIGSEGV crash (fault addr 0x0, pc = 0x0) after 'Initializing backend: Vulkan0' on Adreno 642L by idempotently patching VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device) immediately after createDevice in CMakeLists.txt.
- Resolved all three direct Vulkan 1.1 queries (vkGetPhysicalDeviceFeatures2, vkGetPhysicalDeviceProperties2, vkGetPhysicalDeviceMemoryProperties2) through the instance dispatcher and added a fallback patch for ctx->device.lock()->device.
- Added minimal .env.example template required by the Secrets Gradle Plugin during :app configuration.


## 1.1.0 (code 4) — STABLE [draft]
- **Ngày phát hành:** 2026-12-27 · **Tag:** `v1.1.0` · **Commit:** `untagged` · **Min supported code:** 1

### Tiếng Việt
- Ra mắt màn hình Tạo ảnh AI hoàn toàn offline (Txt2Img → 4K Studio) qua stable-diffusion.cpp với tab điều hướng thứ 5.
- Hỗ trợ gợi ý prompt tự động, 5 phong cách, 4 tỷ lệ khung hình, chế độ Nhanh LCM-LoRA (4–8 bước) và Chất lượng cao (DPM++ 2M).
- Tích hợp VAE rời (ft-mse-840000), Hi-Res Fix 1.5×, giải phóng VRAM/RAM tự động trước khi nâng cấp 2K/4K (Real-ESRGAN + CodeFormer ONNX) và lưu lịch sử tạo ảnh vào Room v4.

### English
- Launched dedicated offline Create AI (Txt2Img → 4K Studio) screen powered by stable-diffusion.cpp with a 5th bottom navigation tab.
- Added auto-enhanced prompts, 5 style presets, 4 aspect ratios, Fast LCM-LoRA mode (4–8 steps), and High Quality mode (DPM++ 2M).
- Added external VAE (ft-mse-840000), Hi-Res Fix 1.5×, low-RAM context handoff before 2K/4K Real-ESRGAN + CodeFormer ONNX post-processing, and Room v4 creation history.


## 1.0.2 (code 3) — STABLE [released]
- **Ngày phát hành:** 2026-12-27 · **Tag:** `v1.0.2` · **Commit:** `untagged` · **Min supported code:** 1

### Tiếng Việt
- Tích hợp pipeline FP16 (RGBA_F16) end-to-end khi xuất PNG 16-bit, TIFF 16-bit và JPEG Ultra HDR (tối đa 24MP khi RAM trống ≥ 3GB và không chạy CodeFormer ONNX).
- Thêm giải mã ảnh RAW (DNG/CR2/NEF/ARW...) bằng LibRaw 0.21.3 (tùy chọn CMake NEXO_ENABLE_LIBRAW, mặc định bật trên CI).
- Hỗ trợ xuất HEIC phần cứng trực tiếp (.heic, API 28+) và JPEG Ultra HDR chuẩn ISO 21496-1 Gainmap (Android 14+), kèm lưới chọn định dạng 3×2.
- Khôi phục tải trực tiếp Stable Diffusion 1.5 (Q4_0 .gguf, 1.57 GB) từ Hugging Face ngay trong ứng dụng.

### English
- Added end-to-end linear FP16 (RGBA_F16) pipeline for 16-bit PNG, 16-bit TIFF, and JPEG Ultra HDR exports (up to 24MP with ≥ 3GB free RAM when CodeFormer ONNX is off).
- Added LibRaw 0.21.3 camera-WB RAW decoder (DNG/CR2/NEF/ARW/etc.) gated by NEXO_ENABLE_LIBRAW (defaults ON in CI).
- Added native hardware HEIC (.heic, API 28+) and ISO 21496-1 JPEG Ultra HDR Gainmap (Android 14+) encoders with a 3×2 export format picker.
- Restored direct in-app HTTPS download for Stable Diffusion 1.5 (Q4_0 .gguf, 1.57 GB) from Hugging Face.


## 1.0.1 (code 2) — STABLE [released]
- **Ngày phát hành:** 2026-12-26 · **Tag:** `v1.0.1` · **Commit:** `untagged` · **Min supported code:** 1

### Tiếng Việt
- Sửa lỗi không hiển thị ảnh xem trước và lỗi Unable to open image bounds stream khi chọn ảnh từ thư viện.
- Xóa bỏ toàn bộ ảnh mẫu và dữ liệu demo; bổ sung trạng thái trống (Empty State) Material 3 cho Dự án, Photo Studio và Video Studio.
- Ưu tiên đề xuất Stable Diffusion 1.5 cho Photo Studio và hỗ trợ nhận diện checkpoint .safetensors, .ckpt, .onnx cùng bộ .mnn.

### English
- Fixed picked photo preview not updating and resolved 'Unable to open image bounds stream' via hardened URI/ImageDecoder import.
- Removed all sample images and demo seed projects, adding Material 3 empty states for Projects, Photo Studio, and Video Studio.
- Prioritized Stable Diffusion 1.5 for Photo Studio with support for .safetensors, .ckpt, and .onnx checkpoints alongside .mnn packs.


## 1.0.0 (code 1) — STABLE [released]
- **Ngày phát hành:** 2026-12-26 · **Tag:** `v1.0.0` · **Commit:** `untagged` · **Min supported code:** 1

### Tiếng Việt
- Khởi tạo Nexo4K với Photo Studio và Video Studio xử lý cục bộ bằng engine C++20.
- Quản lý mô hình AI cục bộ qua SAF và tải HTTPS trực tiếp trong ứng dụng.
- Tối ưu đa nhân work-stealing 8 nhân và ARM NEON SIMD cho Snapdragon 778G.

### English
- Initial Nexo4K release with offline C++20 Photo Studio and Video Studio engines.
- Local AI model management via SAF and direct in-app HTTPS downloads.
- Full 8-core work-stealing thread pool and ARM NEON SIMD tuned for Snapdragon 778G.


---

# Kênh Beta

_Chưa có bản phát hành Beta nào._
