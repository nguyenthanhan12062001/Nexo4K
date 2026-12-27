# Hệ thống Quản lý Phiên bản Ứng dụng & Vòng đời Workflow GitHub — Nexo4K

Hệ thống quản lý **hai đối tượng hoàn toàn độc lập** với không gian Git tag riêng:

| Đối tượng | Nguồn dữ liệu chính | Quy ước Git Tag | Lệnh kiểm tra chính |
|---|---|---|---|
| **Phiên bản ứng dụng** (Stable / Beta) | `version.json` (+ `version.schema.json`) | `vX.Y.Z` (Stable), `vX.Y.Z-beta.N` (Beta) | `./gradlew :validateAppVersion` |
| **Phiên bản Workflow CI/CD** | `.github/workflow-registry.json` + `.github/` + `scripts/ci/` | `wf-vX.Y.Z` | `python3 scripts/ci/workflow_lifecycle.py validate` |

> **Tuyệt đối không trộn tag `v*` (ứng dụng) và `wf-v*` (workflow).**

---

## 1. Bốn GitHub Secrets đang dùng (Ký Release)
Cấu hình trong GitHub → *Settings → Secrets and variables → Actions*:
- `RELEASE_KEYSTORE_BASE64`: Nội dung keystore upload đã mã hóa Base64.
- `RELEASE_STORE_PASSWORD`: Mật khẩu keystore.
- `RELEASE_KEY_PASSWORD`: Mật khẩu khóa.
- `RELEASE_KEY_ALIAS`: **Bắt buộc đặt là `upload`** (khớp với `signingConfigs.release` hiện có trong `app/build.gradle.kts`, không chỉnh sửa `signingConfigs`).

Keystore chỉ được giải mã tạm vào `$RUNNER_TEMP/upload-key.jks` trong lúc build và luôn bị xóa (`shred -u` / `rm -f`) trong bước `if: always()`.

---

## 2. Kiến trúc Workflows (`.github/workflows/` & `.github/actions/`)
- **Composite Actions nội bộ:**
  - `.github/actions/android-setup/action.yml` — Cài đúng JDK 21, Python 3.11, Gradle cache, Android SDK 37.0 (`platforms;android-37.0`), Build Tools 37.0.0, NDK `28.2.13676358`, CMake `3.22.1`.
  - `.github/actions/write-provenance/action.yml` — Ghi `build-provenance.json` + Step Summary tách rõ `workflowMilestoneTag`, `commitSha`, `gitRef`, `app.versionName/versionCode`, danh sách Actions đã ghim SHA-40, kết quả job và SHA-256 artifact.
- **Workflows:**
  - `workflow-validation.yml` — Kiểm tra cú pháp YAML, `jobs`/`needs`, quyền tối thiểu, allow-list secrets, SHA-40 pinning, diff breaking-change, chạy `test_system.py` và `:validateAppVersion` (full Git history).
  - `ci.yml` — Validation + `:app:assembleDebug` + `:app:testDebugUnitTest`.
  - `reusable-android-build.yml` (`workflow_call`) — Build Debug hoặc Release APK/AAB có ký số + `SHA256SUMS.txt` + `build-provenance.json`.
  - `build.yml` — Build artifact thủ công (tách rời Release).
  - `release-stable.yml` — Concurrency `release-stable` (`cancel-in-progress: false`), quyền `contents: write` chỉ cấp riêng cho job `publish`, tạo tag `vX.Y.Z` và GitHub **Latest Release** (`--latest=true`).
  - `release-beta.yml` — Concurrency `release-beta` (`cancel-in-progress: false`), tạo tag `vX.Y.Z-beta.N` và GitHub **Pre-release** (`--prerelease --latest=false`). **Không bao giờ ghi đè Stable Latest.**
  - `workflow-tag.yml` — Gắn tag mốc `wf-vX.Y.Z` riêng cho hạ tầng CI/CD.
  - `workflow-rollback.yml` — Khôi phục độc lập chỉ các tệp Workflow/CI về `target_ref` trên một nhánh riêng và mở PR (không chạm source app, không force-push, không dời tag).

Mọi Action bên ngoài đều được **ghim bằng commit SHA 40 ký tự đầy đủ**.

---

## 3. Quy trình vận hành thường ngày

### A. Quy ước tăng số phiên bản & Phát hành bản Stable mới
- **Quy tắc số phiên bản `X.Y.Z`** (mỗi chữ số `Y`, `Z` tối đa là `9`, vượt `9` tự động nhớ sang chữ số đứng trước):
  - **Sửa lỗi nhỏ (`patch`):** tăng `1.0.x` (ví dụ `1.0.0 → 1.0.1`, `1.0.9 → 1.1.0`, `1.9.9 → 2.0.0`).
  - **Nâng phiên bản lớn (`major`):** tăng `1.x.0` (ví dụ `1.0.1 → 1.1.0`, `1.9.0 → 2.0.0`).
- Dùng lệnh tự động tính/cập nhật `version.json` theo đúng quy tắc và tăng đơn điệu `versionCode`:
  ```bash
  python3 scripts/ci/release_tools.py bump --channel stable --kind patch --note-vi "..." --note-en "..." --apply
  ```
1. Tăng `versionCode` đơn điệu (chưa từng dùng), cập nhật `versionName` (`X.Y.Z`), `tag` (`vX.Y.Z`), `status: "draft"`, `releaseNotes.vi/en`, và con trỏ `channels.stable` trong `version.json`.
2. Mọi phiên bản cũ đã có Git tag (`vX.Y.Z`) trên repo **bắt buộc** phải chuyển `status: "released"` (lệnh `release_tools.py bump --apply` sẽ tự động đồng bộ khi chạy trong Git repo; nếu sửa trong môi trường không có `.git` thì giữ `commit: null` nếu chưa biết chính xác SHA tag để tránh lệch SHA).
3. Chạy kiểm tra cục bộ:
   ```bash
   ./gradlew :validateAppVersion :generateChangelog -PreleaseChannel=stable -PverifyGitVersionHistory=true
   ```
4. Commit & push lên `main`, sau đó chạy workflow **Release Stable** với `expected_tag: vX.Y.Z` (có thể bật `dry_run: true` trước để kiểm chứng).

### B. Phát hành bản Beta mới (độc lập với Stable)
1. Thêm entry `channel: "beta"`, `versionName: "X.Y.Z-beta.N"`, `tag: "vX.Y.Z-beta.N"`, `versionCode` lớn hơn mọi mã đã cấp.
2. Chỉ cập nhật `channels.beta` — giữ nguyên `channels.stable`.
3. Chạy workflow **Release Beta** với `expected_tag: vX.Y.Z-beta.N`.

### C. Sửa changelog của bản đã phát hành
- Được phép chỉnh `releaseNotes.vi/en` của bản `status: "released"` **miễn là giữ nguyên** `versionName`, `versionCode`, `channel`, `tag`, `commit`.
- Chạy `./gradlew :generateChangelog` để cập nhật lại `docs/CHANGELOG.md`, `docs/CHANGELOG_STABLE.md`, `docs/CHANGELOG_BETA.md`.

### D. Quản lý mốc phiên bản & Rollback Workflow
- Kiểm tra cục bộ:
  ```bash
  python3 scripts/ci/workflow_lifecycle.py validate
  python3 scripts/ci/workflow_lifecycle.py diff --from wf-v1.0.0 --to HEAD
  ```
- Quy tắc gắn mốc `wf-v*`:
  - **patch**: sửa nhỏ YAML/log/cache → không bắt buộc gắn tag mới.
  - **minor**: thêm job/step/workflow tương thích ngược → gắn `wf-vX.(Y+1).0`.
  - **major**: xóa/đổi tên workflow/job, đổi inputs/outputs/secrets `workflow_call`, nâng `permissions` → bắt buộc gắn `wf-v(X+1).0.0`.
- Khôi phục độc lập không ảnh hưởng source app:
  ```bash
  python3 scripts/ci/workflow_lifecycle.py rollback --to wf-v1.0.0          # xem trước
  python3 scripts/ci/workflow_lifecycle.py rollback --to wf-v1.0.0 --apply  # áp dụng vào working tree
  ```
  Hoặc chạy **Rollback Workflows Independently** trên GitHub Actions để tạo PR tự động.

---

## 4. Khởi tạo Git lần đầu (khi đẩy dự án lên GitHub)
Dự án trong môi trường AI Studio chưa có thư mục `.git`. Khi bạn đồng bộ hoặc xuất dự án về máy:
```bash
git init -b main
git add .
git commit -m "chore: initial Nexo4K with version.json and workflow lifecycle"
git tag -a wf-v1.0.0 -m "Workflow wf-v1.0.0 [major]: initial CI/CD governance"
git remote add origin <URL-repo-GitHub-của-bạn>
git push -u origin main --tags
```
Sau đó chạy **Release Stable** (`expected_tag: v1.0.0`) khi đã khai báo đủ 4 secrets ký số trên GitHub.
