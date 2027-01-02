# TFT AI Voice Coach (Android)

Ứng dụng Android siêu nhẹ (**Kotlin + Jetpack Compose + Material 3**) đóng vai trò **HLV Giọng nói (AI Voice Coach)** cho **Đấu Trường Chân Lý (TFT Mobile)**.

## Nguyên tắc thiết kế
- **Anti-Cheat Safe (Read-Only):** Chỉ đọc màn hình qua `MediaProjection` + `Overlay` + `Text-to-Speech`. Không sử dụng `AccessibilityService` tự thao tác và không can thiệp bộ nhớ game.
- **Nhẹ & Mượt:** APK Release tối ưu R8 Full Mode + lọc kiến trúc `arm64-v8a` (< 25 MB), dùng ML Kit OCR qua Google Play Services (không nhúng model OCR hay OpenCV vào APK).
- **Độ trễ thấp:** Hệ thống 2 bộ não (`FastBrainEngine` cục bộ < 50ms + `DeepBrainEngine` SSE Streaming + Combat Pre-fetching < 1.5s) kết nối thẳng tới `StreamingTTSManager` tiếng Việt.

## Tiến độ triển khai
- [x] **Giai đoạn 1:** Cấu trúc Gradle Kotlin DSL, R8/ProGuard, GitHub Actions CI/CD, Room Database 6 bảng bật WAL + `ForeignKey` (`ON DELETE CASCADE` / `ON DELETE SET NULL`) + `@Index` + `@Transaction`.
- [x] **Giai đoạn 2:** `EncryptedSharedPreferences`, Gemini & OpenAI OkHttp3 SSE Streaming Client, `DataSyncManager` đồng bộ `tft_patch_data.json` + cache offline, và `StreamingTTSManager` tách câu theo luồng hỗ trợ `QUEUE_ADD` / `QUEUE_FLUSH`.
- [x] **Giai đoạn 3:** `ScreenCaptureService` (`MediaProjection` + ROI Cropper + Semi-Auto Scouting) & `VisionEngine` (ML Kit OCR).
- [x] **Giai đoạn 4:** `FastBrainEngine`, `DeepBrainEngine` (Pre-fetching + Context Builder), `PostGameReflectionEngine`, và `CoachSessionOrchestrator`.
- [x] **Giai đoạn 5:** Giao diện Jetpack Compose Material 3 (`MainActivity`, `MainScreen`, `MainViewModel`) + `FloatingOverlayService` (Liquid Glass) & nối toàn bộ luồng dữ liệu.

## Build & Kiểm thử cục bộ
```bash
# Chạy toàn bộ Unit Test (Room WAL/FK, MockWebServer SSE, StreamingTTS)
./gradlew testDebugUnitTest

# Build bản Release R8 (arm64-v8a)
./gradlew assembleRelease
```

## TFT AI Research Lab (môi trường nghiên cứu offline)

Module Python riêng cho AI tự chơi, học tăng cường, đánh giá đối chứng và chạy worker trên Samsung A90/Termux. Không thay đổi Android Voice Coach hoặc luồng ký APK release. Xem [Research Lab — hướng dẫn và kết quả](research_lab/README.md).

### Remote AI Server v0.2 (Android + A90 / Ubuntu)

FastAPI/WebSocket riêng, token xác thực, Tailscale/HTTPS, dashboard Android, điều khiển training, checkpoint, benchmark, history và bridge cho Telegram. Xem [hướng dẫn triển khai Remote Server](research_lab/REMOTE_SERVER.md).

- [Video Learning / Telegram menu](research_lab/VIDEO_LEARNING.md) — nghiên cứu offline và điều khiển qua /research.

- [Data Hub v0.3 — corpus, provenance, offline evaluation](research_lab/DATA_HUB.md)
