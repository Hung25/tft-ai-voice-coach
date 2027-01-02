# Remote Research Lab 0.2 — kiểm tra Cloud

- Base: `research-lab/v0.1`, commit `2a978d4`. Không thay đổi Android Voice Coach core, OCR, TTS, Room schema hoặc signing workflow; thêm tab remote và network/backup policy.
- Python 3.12.16; FastAPI 0.141.1, Pydantic 2.13.4, Uvicorn 0.52.1, WebSockets 16.0, HTTPX 0.28.1 trong Cloud.
- `python3 -m unittest discover -s research_lab/tests -v`: **25 / 25 đạt, 0 lỗi, 0 skip**. 12 test v0.1 + 13 test remote. Có thực thi HTTPS/WSS qua socket local, kill process, phục hồi checkpoint, kết nối lại, kiểm soát token, body size, state/action validation, pause/resume/stop, priority inference, lock, model history/import, Telegram allowlist và opt-in update.
- `bash -n` tất cả script Bash research: đạt.
- Android: Gradle 8.14, AGP 8.9.1, SDK 35, Build Tools 35.0.0, Temurin JDK 21; `testReleaseUnitTest`: **48 / 48 đạt, 0 lỗi, 0 skip**, gồm 3 test mới RemoteResearchApi + 45 test hiện có. Kiểm tra MockWebServer header Authorization, lỗi HTTP, output JSON và WebSocket reconnect. Compile Kotlin/Java release đạt.
- Cloud chạy Q-learning CPU tiếp tục 5.000 → 5.500 trận qua server, 30 inference đồng thời training; observed `waiting_inference`; xem `benchmarks/remote-cloud-smoke.json`. Kết quả mô phỏng không tương đương rank TFT.

## Chưa kiểm chứng trực tiếp

- Mini PC chưa mua, A90 không kết nối SSH từ Cloud: chưa chạy script systemd/Termux/proot trên máy thật hay đo nhiệt độ, RAM, tốc độ 4G/5G.
- Tailscale ACL, kết nối inbound Android/A90, certificate pin với thiết bị thật và UI trên điện thoại cần smoke test thiết bị thật. Cloud TLS test dùng certificate trust bình thường; Android pin policy được compile và test format, chưa chạy chứng chỉ A90.
- Adapter Telegram có test phân quyền và command dispatch, chưa cài vào bot thật/chưa gửi Telegram. Không yêu cầu/bảo lưu Telegram bot token hoặc API token trong repo.
- Không triển khai chơi game thật. Q-learning/heuristic hiện là engine inference; llama.cpp/PyTorch/OpenCV chưa được cài vì Q-table phù hợp CPU/A90 và không cần model nặng.

## Android Release

- `./gradlew :app:assembleRelease :app:testReleaseUnitTest`: **BUILD SUCCESSFUL** (60 tasks, R8 + packaging completed).
- APK: `com.tftcoach.app`, versionName 1.0.7, versionCode 8, minSdk 26, targetSdk 35. Size 2,825,977 bytes.
- SHA-256: `5398b4172d5217a4111be8400553c9ecc25def036c5019b4aa1862eee812bf64`.
- `apksigner verify --verbose --print-certs`: verified APK Signature Scheme v2. Cloud used Android Debug signing fallback, **not** the user's existing release key. Build on A90 using the existing private keystore to upgrade an installed production APK. No private key was added to Git.
- Build and unit tests ran on Cloud; installing and launching on a physical Android device remains to be verified.
