# Kế hoạch Thiết kế App Tăng Chất Lượng Ảnh & Video AI

> **Trạng thái:** Đang thảo luận & chốt ý tưởng (chưa bắt đầu viết code).
> **Lưu ý:** App cá nhân chạy trên máy của chủ dự án; các vấn đề liên quan đến quy định phát hành, quyền truy cập Play Store, dung lượng APK và bản quyền model sẽ được ghi chú riêng vào `ghichuphathanh.md` khi bắt đầu triển khai.

---

## 1. Mục tiêu sản phẩm
- **Đầu vào:** Mọi loại **ảnh & video** (người thật, chân dung, ảnh cũ, phong cảnh/đời thường, anime, game, video quay màn hình).
- **Đầu ra kỳ vọng:** **Sắc nét hơn, chi tiết hơn, màu sâu và nổi khối HDR hơn.**
- **Điều khiển trực quan:** Không ép người dùng chọn tên model kỹ thuật; chỉ cần chọn **Loại nội dung** và **3 mức độ "đẹp"**:
  1. **Tự nhiên** *(không thay đổi nhiều)*
  2. **Đẹp hơn** *(nâng cấp rõ rệt, trung thành pixel gốc)*
  3. **Tái tạo chi tiết** *(sáng tạo / AI tự vẽ thêm chi tiết dựa trên bố cục gốc)*

---

## 2. Thiết bị mục tiêu & Nguyên tắc kỹ thuật
- **SoC:** Qualcomm Snapdragon 778G (SM7325)
- **CPU:** Kryo 670 (1× A78 + 3× A78 + 4× A55)
- **GPU:** Adreno 642L (Vulkan 1.1, OpenCL 2.0 FP16)
- **NPU/DSP:** Hexagon 770 (~12 TOPS INT8)
- **RAM:** **8GB RAM thật + 2GB RAM ảo (Swap)**
  - Ngân sách RAM thực tế cho app sau khi trừ Android 13+: **~3.8–4.8 GB**.
  - RAM ảo chỉ xem là lớp đệm chống văng app (OOM), không thiết kế để model thường xuyên tràn sang swap (vì băng thông chậm hơn nhiều so với LPDDR4X).
- **Hệ điều hành:** Android 13+
- **ABI mục tiêu:** Chỉ build **`arm64-v8a`** (giảm dung lượng APK & thời gian build NDK).

---

## 3. Ma trận 3 Mức độ "Đẹp"

| Mức độ | Kết quả kỳ vọng | Ảnh tĩnh | Video |
| :--- | :--- | :--- | :--- |
| **1. Tự nhiên** | Giữ sát 100% gốc; sạch nhiễu/nén, nét vừa, HDR nhẹ. | GPU HDR Shader nhẹ (Deband + Clarity + AMD CAS + ACES nhẹ) + AI nhẹ tuỳ chọn (`Real-ESRGAN x4v3` hoặc `Real-CUGAN conservative`). | GPU HDR Shader + tuỳ chọn `Real-ESRGAN x4v3` / `Real-CUGAN` nhẹ → xuất `HEVC 10-bit` bitrate cao. |
| **2. Đẹp hơn** | Sắc nét sâu, HDR rõ khối, khử vỡ nén, cứu mặt mờ, mượt 60fps; **không bịa thêm vật thể**. | `Real-ESRGAN` (`4x-UltraSharp` / `x4plus`) / `Real-CUGAN` / `SwinIR` / `HAT-S` + **`CodeFormer`** *(khi có mặt người thật, chỉnh `w`)* + HDR Shader đầy đủ → 1024px / 2K / 4K. | `Real-ESRGAN` / `Real-CUGAN` (bản nhanh) + **`RIFE`** *(30→60fps)* + HDR Shader + `HEVC 10-bit`. |
| **3. Tái tạo chi tiết** | AI tự vẽ lại chi tiết (ánh sáng, mây trời, hoa cỏ, kết cấu da/vải...) dựa trên bố cục gốc, kèm HDR rực rỡ. | **`DreamShaper (SD 1.5 Img2Img)`** + **`ControlNet (Tile/Canny)`** + LoRA đã merge + thanh trượt *Mức tái tạo (Denoising Strength)* → `Real-ESRGAN` (2K) → HDR Shader (Bloom + ACES + CAS). *(Tuỳ chọn Cloud AI vẫn đang cân nhắc — xem mục 8.)* | Không chạy diffusion từng frame trên 778G (quá chậm & nhấp nháy). Dùng **Cinematic Max** (HDR + Bloom + Clarity + AI upscale + `RIFE 60fps`), kèm nút **trích 1 khung hình (Keyframe)** để tái tạo ảnh tĩnh Mức 3 *(có thể nghiên cứu truyền màu/ánh sáng bằng Optical Flow ở phase sau)*. |

**Bộ chọn "Loại nội dung":** `Tự động` / `Đời thường & Phong cảnh` / `Chân dung & Ảnh cũ` / `Anime & Game`.
*(Không chạy `CodeFormer` lên nhân vật game/anime cách điệu.)*

---

## 4. Đánh giá & Lọc danh sách mô hình AI

### Ưu tiên giữ / hỗ trợ
| Model / Thành phần | Vai trò | Ghi chú trên 778G / 8GB RAM |
| :--- | :--- | :--- |
| **`Real-ESRGAN`** | Upscale ảnh/video chủ lực (`x4v3`, `animevideov3`, `x4plus`, `4x-UltraSharp`) | Chạy ổn định trên MNN OpenCL / NCNN Vulkan; tiling `256–384px` ổn trên 8GB. |
| **`Real-CUGAN`** | Upscale anime, game cách điệu, tranh vẽ, chữ | Nhẹ, hỗ trợ chế độ `conservative` giữ nét gốc rất tốt; tile có thể tới `512px`. |
| **`CodeFormer`** *(+ `YuNet` dò mặt)* | Phục hồi khuôn mặt người thật mờ/ảnh cũ | Chọn làm model mặt chính vì có thanh trượt **`w` (0–1)** kiểm soát độ giống mặt gốc. |
| **`RIFE`** *(v4.13–v4.22)* | Nội suy khung hình video (30 → 60fps) | Khả thi tốt ở 480p–720p, clip ngắn 1080p vẫn gánh được. |
| **`DreamShaper` (SD 1.5 fine-tune)** | **Img2Img** tái tạo chi tiết Mức 3 (thay thẳng base UNet của SD 1.5) | Chạy tốt với 8GB RAM khi sequential unload; hỗ trợ `512×512`, `512×768`, `768×512` (giữ tỉ lệ gốc). |
| **`ControlNet` (`Tile` / `Canny`)** | Giữ bố cục & dáng nhân vật khi chạy DreamShaper Img2Img | Nhờ 8GB RAM nên khả thi ở FP16/INT8. |
| **`Fantasy LoRA` (hoặc style LoRA khác)** | Tạo chất ánh sáng/chi tiết theo phong cách | **Khuyên merge sẵn vào checkpoint trước khi export `.mnn`** để tiết kiệm RAM & đơn giản runtime. |
| **`HAT-S`** | Upscale Transformer hạng nặng (chỉ ảnh tĩnh, gói Pro) | Đẹp hơn Real-ESRGAN nhưng chậm hơn nhiều, cần tile nhỏ (`128–192px`). |
| **`SwinIR`** | Khử nhiễu / khử nén JPEG (tuỳ chọn) | Phần SR trùng & thua HAT, nhưng đáng cân nhắc riêng bản denoise/JPEG artifact removal. |
| **GPU HDR Post-processing Shader** | ACES/Filmic Tone Map, Bloom/Glow, Clarity (Local Contrast), Deband, AMD CAS/RCAS, 3D LUT/Vibrance | Chạy cực nhanh (< 100ms/ảnh, gần real-time cho video) trên Adreno 642L; tạo hiệu ứng sắc nét/HDR rõ nhất. |

### Loại khỏi mặc định / Để Experimental
- **`SDXL`:** Quá nặng với 8GB RAM thật (tràn sang 2GB swap sẽ rất chậm) → chỉ để nhãn *Experimental (RAM 12GB+)*.
- **`GFPGAN`:** Trùng chức năng với `CodeFormer` và kém linh hoạt hơn (không có thanh `w` ở v1.4) → không đưa vào gói mặc định.
- **`BasicVSR++`:** Rào cản lớn nhất là toán tử `DCNv2` khó tăng tốc trên mobile OpenCL/Vulkan (dễ fallback CPU) + ngốn RAM buffer đa frame → loại khỏi bản đầu.

---

## 5. Pipeline xử lý đề xuất

### A. Ảnh Mức 3 — Remaster AI (tạo lại từ ảnh gốc)
```text
Ảnh gốc (giữ đúng tỉ lệ, chọn bucket ~512px: 512×512 / 512×768 / 768×512)
  → [MNN + OpenCL, Sequential Stage Offload]
      1. CLIP Text Encoder          → (unload)
      2. VAE Encoder (Img2Img)      → (unload)
      3. DreamShaper SD 1.5 UNet (+ Fantasy LoRA đã merge, tuỳ chọn ControlNet) → (unload)
      4. VAE Decoder (tiled)        → (unload)
  → 5. Real-ESRGAN (tiled, 2x/4x)   → 1024px hoặc 2K (2048px)
  → 6. HDR Post-processing Shader   → ACES Tone Map + Bloom + Clarity + Deband + AMD CAS + Vibrance
  → Xuất PNG / JPEG / HEIF chất lượng cao (mở rộng Ultra HDR sau)
```

### B. Ảnh Mức 1–2 — Phục hồi & Nâng nét
```text
Ảnh gốc
  → (Tuỳ chọn) Khử nhiễu / nén (SwinIR / Real-CUGAN conservative)
  → Upscale (Real-ESRGAN / Real-CUGAN / HAT-S, tiled + overlap feathering)
  → (Nếu chọn Chân dung / phát hiện mặt thật) YuNet → CodeFormer (w) → blend lại
  → HDR Post-processing Shader
  → Xuất ảnh
```

### C. Video — Sắc nét, HDR, 60fps
```text
Video đầu vào (1080p / khác)
  → Hardware Decode (MediaCodec)
  → (Tuỳ chọn) AI nhẹ từng frame (Real-ESRGAN / Real-CUGAN)
  → (Tuỳ chọn) RIFE (30fps → 60fps)
  → GPU HDR Shader (Deband + Clarity + Tone Map + Bloom + Vibrance + AMD CAS)
  → Hardware Encode (HEVC 10-bit bitrate cao 20–50 Mbps nếu máy hỗ trợ, fallback H.264) + giữ nguyên Audio gốc
```

---

## 6. Kiến trúc phần mềm: Đa module + Kotlin (UI) / C++20 (Core)

### Phân vai Kotlin vs C++
- **Kotlin (Jetpack Compose):**
  - UI, Navigation, MVI (`UiState` / `UiEvent` / `Effect`), thanh trượt so sánh Trước/Sau, Model Manager UI.
  - Android SDK APIs: **Photo Picker** (`PickVisualMedia`), **MediaStore**, **SAF** (import model), **Foreground Service + Notification + WakeLock**, đọc RAM/nhiệt độ/khả năng encoder 10-bit (`MediaCodecList`).
  - Coroutines & quản lý huỷ tác vụ (truyền xuống `std::atomic<bool>`).
- **C++20 (NDK / CMake — `arm64-v8a`):**
  - **Inference Engine:** `MNN + OpenCL` *(bật OpenCL kernel cache + khai báo `libOpenCL.so` `required="false"` trên Android 13+, fallback Vulkan/CPU)* + tuỳ chọn `NCNN + Vulkan`.
  - **Sequential Stage Orchestrator & Memory Budget Manager:** Load/unload từng stage, tile pool, kiểm soát RAM trống.
  - **Image Core:** Tiling + overlap feather blending, aspect-preserving resize, face blend, NEON FP16.
  - **HDR GPU Shader Pipeline:** OpenGL ES 3.x / Vulkan / OpenCL.
  - **Video Frame Processing:** Zero-copy qua `AHardwareBuffer` / `Surface`.
  - **An toàn JNI:** Không copy `Bitmap`/`ByteArray` lớn từng tile (`AndroidBitmap_lockPixels`, `DirectByteBuffer`, `AHardwareBuffer`); bắt toàn bộ exception trong C++ và trả mã lỗi có cấu trúc → Kotlin bọc thành `Result<T>`.

### Phác thảo cấu trúc module (Feature-first + API/Impl)
- `:app` — Entry point, DI wiring, Navigation host.
- `:core:model` *(pure Kotlin)* — Immutable domain models, typed request/response, enum mức độ/nội dung, lỗi.
- `:core:common` *(pure Kotlin)* — Helpers `Result`, dispatchers, `TileCalculator`.
- `:core:designsystem` — Theme M3, shared composables (Before/After slider, telemetry chips...).
- `:core:media` — Photo Picker, MediaStore, SAF, capability check, Foreground Service wrapper.
- `:core:ai-engine:api` — Kotlin interfaces cho Engine, Stage Runner, Model Registry, HDR Config.
- `:core:ai-engine:impl` — JNI bridge + C++20 core (`MNN + OpenCL`, tuỳ chọn `NCNN + Vulkan`, HDR shaders, tiling).
- `:feature:home:api` / `:impl` — Chọn ảnh/video, chọn nhanh preset, lịch sử gần đây (nếu làm).
- `:feature:studio:api` / `:impl` — Preview Trước/Sau, chọn Loại nội dung & 3 Mức độ, thanh kéo tinh chỉnh, tua frame video.
- `:feature:processing:api` / `:impl` — Tiến độ theo stage/tile/frame, ETA, RAM/nhiệt độ, nút Huỷ, lưu/chia sẻ kết quả.
- `:feature:models:api` / `:impl` — Quản lý mô hình (truy cập từ `Cài đặt` hoặc dẫn tắt từ Studio).
- `:feature:settings:api` / `:impl` — Backend GPU/CPU, tile size, định dạng xuất, cache OpenCL, thông tin máy.

*(Ràng buộc: `:feature:<A>` chỉ giao tiếp với `:feature:<B>` qua `:api` hoặc `:core:*`; `:core:model` & `:core:common` không import `android.*`.)*

---

## 7. Quản lý mô hình (`Cài đặt → Quản lý mô hình`)
- **3 cách nạp model:**
  1. **Tải trong app** (nền qua `WorkManager`/Foreground Service, có **HTTP Resume**, %, MB/s, ETA, Tạm dừng/Huỷ, **check SHA-256**, danh sách nguồn nằm trong `catalog.json`).
  2. **Import từ máy (SAF):** Chọn `.zip` hoặc file lẻ — tiện nhất cho model tự convert & merge LoRA trên PC.
  3. **Dán URL trực tiếp:** Thử nhanh link model ngoài.
- **Tổ chức theo Gói mô hình (Model Pack):**
  - *Gói Cơ bản (~15–30 MB):* `Real-ESRGAN x4v3` + `Real-CUGAN conservative`
  - *Gói Nâng nét Ảnh (~35–80 MB):* `4x-UltraSharp` / `x4plus` + `SwinIR` / `HAT-S`
  - *Gói Phục hồi Mặt (~190 MB):* `YuNet` + `CodeFormer` FP16
  - *Gói Video 60fps (~15 MB):* `RIFE v4.x`
  - *Gói Tái tạo AI — DreamShaper (~1.2–2.0 GB):* **tách rõ từng file con** (`tokenizer`, `clip_text_encoder`, `vae_encoder`, `vae_decoder`, `unet_dreamshaper_merged`, tuỳ chọn `controlnet_tile/canny`) để dễ thay riêng file `UNet` khi đổi LoRA/checkpoint.
- **Lưu trữ:** Bộ nhớ riêng của app (`filesDir/models` hoặc `getExternalFilesDir("models")`) để C++ đọc trực tiếp không cần quyền bộ nhớ rộng. Có thống kê dung lượng, check dung lượng trống trước khi giải nén, nút xoá từng gói và nút xoá **OpenCL kernel cache**.
- **Dẫn tắt thông minh:** Khi chọn chế độ ở Studio mà chưa có gói model → hiện nút **"Tải gói cần thiết"** chuyển thẳng đến đúng mục trong Quản lý mô hình.
- **Lưu ý convert:** `Real-ESRGAN`, `Real-CUGAN`, `RIFE`, `CodeFormer` sẵn bản NCNN/ONNX; riêng `DreamShaper SD 1.5` dạng `.mnn` có thể cần convert 1 lần bằng `MNNConvert` trên PC rồi import theo `manifest.json`.

---

## 8. Các mục còn CHƯA CHỐT (cần bàn tiếp trước khi code)
- [ ] **Đóng gói sẵn model trong APK:** Để trống hoàn toàn (tải trong Cài đặt) hay nhúng sẵn 1 model siêu nhẹ (~2.5 MB) để mở app test ngay?
- [ ] **Nguồn model `DreamShaper .mnn`:** Có sẵn link/file chưa, hay cần kèm hướng dẫn/script convert sang `.mnn` + schema `manifest.json`?
- [ ] **Mức 3 cho Ảnh tĩnh:** **100% Offline** (DreamShaper MNN + OpenCL), hay có thêm tuỳ chọn **Cloud AI** *(nút phụ khi muốn chất lượng tái tạo cao nhất trong vài giây)*?
- [ ] **Engine runtime:** Chỉ **`MNN + OpenCL`**, hay hỗ trợ song song **`NCNN + Vulkan`** (cho Real-ESRGAN / Real-CUGAN / RIFE)?
- [ ] **Video Mux / Audio:** Viết thẳng bằng NDK (`AMediaCodec` / `AMediaMuxer`) trong C++, hay Kotlin điều phối `MediaCodec` rồi đẩy `Surface`/`AHardwareBuffer` sang C++?
- [ ] **Lịch sử xử lý cục bộ (Room)** & **xử lý hàng loạt ảnh (batch):** Có làm ngay ở bản v1 không?
- [ ] **UI / UX:** Phong cách **Dark theme studio**, số tab điều hướng, mức độ lộ thông số nâng cao (đơn giản hay chuyên sâu).
- [ ] **Tên app** (và `applicationId` riêng).
- [ ] **Thứ tự triển khai:** Làm khung đa module + HDR Shader + Studio Ảnh trước hay dựng song song cả Video ngay?
