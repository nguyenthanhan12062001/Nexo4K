# Context & Error Analysis: Stable Diffusion Vulkan SIGSEGV Crash

## 1. Đang fix lỗi gì?
Chúng ta đang khắc phục lỗi crash native **`SIGSEGV` (Fatal signal 11, fault addr 0x0, pc = 0x0000000000000000)** trong thư viện native `libnexo4k_native.so`. Lỗi xảy ra khi ứng dụng (trên các thiết bị Android như Motorola Edge 20, Snapdragon 778G, Adreno 642L, Android 13) khởi chạy tính năng tạo ảnh Stable Diffusion 1.5 (`dreamshaper_sd15`) với **GPU (Vulkan) Acceleration** được bật. Logcat ghi nhận crash xảy ra ngay sau log `Initializing backend: Vulkan0`.

## 2. Vấn đề gì?
- Trong mã nguồn `ggml-vulkan.cpp` (thuộc `leejet/stable-diffusion.cpp` / `ggml`), `VULKAN_HPP_DEFAULT_DISPATCHER` chỉ được khởi tạo cho Vulkan Instance (`VULKAN_HPP_DEFAULT_DISPATCHER.init(vk_instance.instance);`), nhưng **chưa được khởi tạo cho Logical Device** (`VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device);`) ngay sau khi tạo device (`device->device = device->physical_device.createDevice(device_create_info);`).
- Do đó, các con trỏ hàm Vulkan ở cấp độ device (như `vkGetBufferDeviceAddress`, `vkGetDeviceQueue2`, các hàm extension như `pfn_vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR`,...) bị trả về `nullptr`.

## 3. Nguyên nhân?
- Cấu hình dynamic dispatch của Vulkan-Hpp (`VULKAN_HPP_DISPATCH_LOADER_DYNAMIC = 1`) yêu cầu `VULKAN_HPP_DEFAULT_DISPATCHER` phải được bind (`init`) với cả `VkInstance` và `VkDevice` tương ứng. Khi thiếu `init(device->device)`, mọi lời gọi hàm Vulkan thông qua dispatcher ở cấp độ device sẽ trỏ tới địa chỉ `0x0` (`nullptr`).
- Khi tiến trình thực thi gọi đến một hàm Vulkan device-level bất kỳ trong quá trình cấp phát buffer hoặc khởi tạo pipeline Vulkan trên GPU Adreno, CPU cố gắng nhảy tới địa chỉ `0x0` gây ra lỗi truy cập vùng nhớ trái phép (`SEGV_MAPERR`).

## 4. Hậu quả?
- Ứng dụng bị văng (crash) hoàn toàn ngay lập tức khi người dùng nhấn tạo ảnh hoặc khởi tạo pipeline Stable Diffusion với GPU Vulkan.
- Trải nghiệm người dùng bị gián đoạn, không thể tận dụng khả năng tăng tốc phần cứng GPU trên thiết bị di động.
