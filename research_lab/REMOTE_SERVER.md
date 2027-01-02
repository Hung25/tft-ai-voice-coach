# TFT AI Research Lab 0.2 — Remote AI Server

Nhánh `research-lab/remote-server` tiếp tục từ Research Lab v0.1. Android 1.0.7 có tab **AI Server**. Backend chạy mô hình Q-learning CPU ở nhà; điện thoại chỉ gửi observation mô phỏng nhỏ và nhận action/metrics. Không tải model, không tự thao tác game thật, không dùng API GPT/Gemini trả phí.

## Kiến trúc

```
Android (OkHttp / WebSocket / Android Keystore)
  → HTTPS trong tailnet Tailscale hoặc HTTP localhost trong SSH tunnel
  → FastAPI + token riêng từng thiết bị
  → inference từ snapshot chỉ đọc (Q-table / heuristic fallback)
     └── trainer duy nhất, Q-learning + benchmark trên môi trường độc lập
         ├── job.json + policy.json (atomic checkpoint)
         ├── versions/ (model snapshot, tối đa 64)
         └── history.sqlite3 (WAL, lịch sử đánh giá/inference/log)
```

Backend mặc định chỉ lắng nghe `127.0.0.1:8766`; từ chối wildcard, public IP và IP LAN thông thường để tránh vô tình công khai API. Direct Tailnet IPv4/IPv6 có TLS; Ubuntu ưu tiên Tailscale Serve HTTPS. Không dùng Funnel, port forwarding hoặc certificate trust-all. Các thiết bị vẫn có thể kết nối qua Wi-Fi/LAN/4G/5G khi Tailscale đang hoạt động. HTTP chỉ được app Android cho phép với localhost/127.0.0.1.

### Tài nguyên và lưu trữ

- Xeon W-1370 8C/16T, RAM 16 GB, SSD 256 GB: không cần GPU. Service Ubuntu giới hạn 300% CPU (tối đa khoảng 3 logical cores tổng), 6 GiB RAM, 64 tasks; có thể điều chỉnh bằng `systemctl edit tft-research` sau khi đo thực tế. Q-table hiện tại chỉ sử dụng 1 trainer thread; 2 inference slots; 4 WebSockets; giới hạn HTTP body 16 KiB và kết nối uvicorn 24.
- Khi inference đến, trainer chờ ở ranh giới giữa các trận giả lập (và giữa các trận benchmark) cho đến khi không còn inference và qua thời gian grace 1 giây. Tự tiếp tục nếu RAM/nhiệt độ cho phép. Không hủy ngang một vòng để giữ tính nhất quán.
- Giới hạn RAM mềm theo MemAvailable (Ubuntu 512 MB, mặc định 256 MB); tạm dừng nếu nhiệt độ CPU đọc được vượt 85°C. Termux có thể không đọc được /proc hoặc cảm biến; dashboard hiển thị “—” chứ không giả số liệu. Giới hạn RAM cứng của systemd không áp dụng trong Termux/proot.
- Ghi checkpoint mỗi 20 trận và khi pause/stop/shutdown; job đang running tự tiếp tục từ checkpoint khi restart. Nếu tắt nguồn đột ngột có thể mất tối đa 19 trận từ checkpoint gần nhất (hoặc batch đang ghi). Pause/evaluation có thể bắt đầu lại phần benchmark, không học trong benchmark.
- Start luôn tiếp tục model working latest; chọn snapshot chỉ đổi inference, không rollback trainer. Mỗi job hoàn thành có snapshot và benchmark 100 trận mỗi chính sách. 200 báo cáo, 1000 log, 1000 inference gần nhất, 64 snapshot; phiên bản được chọn không bị tự dọn. Lưu trữ data ngoài Git. Chỉ dùng một backend/CLI writer cho data directory.
- Hiện chưa cần llama.cpp, PyTorch CPU hay OpenCV trên A90: Q-learning có chi phí cực thấp; OCR hiện tại vẫn là module Android read-only. Sau khi có Mini PC mới cân nhắc thêm engine ML/LLM CPU tùy số liệu benchmark; API không phụ thuộc LLM.

## Data Hub v0.3

[DATA_HUB.md](DATA_HUB.md): kiểm tra 3 nguồn, audit dữ liệu, kho bằng chứng, model CPU offline có cổng quyền sử dụng và menu Kho dữ liệu. Không tải tự động.

## Video Learning và menu Telegram (v0.2.1)

Xem [VIDEO_LEARNING.md](VIDEO_LEARNING.md) để cài OCR video local, học từ nhãn đã xác minh và tích hợp menu /research dạng inline button, giữ tương thích lệnh cũ.

## A. Chạy trên A90 trước

Tách repo Research khỏi thư mục build APK và Telegram bot hiện tại.

```bash
git clone -b research-lab/remote-server https://github.com/Hung25/tft-ai-voice-coach.git ~/tft-remote
cd ~/tft-remote
bash scripts/install-research-termux.sh
```

Installer tạo venv riêng và token ngẫu nhiên trong `~/.config/tft-research/tokens` (mode 0600). Không gửi token vào Telegram/chat/Git. Một token mỗi dòng, tối đa 32, có thể tạo token thiết bị mới bằng `python -c 'import secrets;print(secrets.token_urlsafe(32))'` rồi thêm bằng editor trực tiếp trên server và restart backend để nạp token mới.

FASTAPI phụ thuộc Pydantic v2; một số ABI/Python Termux không có wheel cho pydantic-core. Script dùng wheel-only để tránh vô tình biên dịch Rust nặng trên điện thoại. Nếu báo thiếu wheel, **dùng Ubuntu proot** (cùng Python package trên ARM64); chưa test thực tế ROM của A90:

```bash
pkg install proot-distro openssl tmux
# Chỉ install một lần nếu chưa có Ubuntu proot
proot-distro install ubuntu
mkdir -p ~/.local/share/tft-research ~/.config/tft-research
chmod 700 ~/.config/tft-research
# Tạo token nếu chưa có (không ghi đè token đang dùng)
test -f ~/.config/tft-research/tokens || (umask 077; python -c 'import secrets;print(secrets.token_urlsafe(32))' > ~/.config/tft-research/tokens)
tmux new -s research
proot-distro login ubuntu --bind "$HOME/tft-remote:/opt/tft-research-src" \
    --bind "$HOME/.local/share/tft-research:/data" --bind "$HOME/.config/tft-research:/config"
# bên trong Ubuntu proot
apt-get update && apt-get install -y python3 python3-venv openssl
python3 -m venv /opt/tft-research-venv
cd /opt/tft-research-src
/opt/tft-research-venv/bin/pip install -r research_lab/remote/requirements-test.txt
/opt/tft-research-venv/bin/python -m unittest discover -s research_lab/tests -v
/opt/tft-research-venv/bin/python -m research_lab.remote --data-dir /data --token-file /config/tokens
```

Proot không dùng systemd. Chạy trong tmux, giữ Termux/Tailscale không bị ROM giới hạn nền; Ctrl+B rồi D để tách phiên. Nếu native venv đã cài thành công:

```bash
tmux new -s research
cd ~/tft-remote
bash scripts/start-research-termux.sh
```

Dùng `termux-wake-lock` khi thực sự cần giữ phiên và theo dõi nhiệt/điện; đừng chạy build APK nặng đồng thời với training dài trên A90. Dùng Ctrl+C để dừng backend có checkpoint.

### Kết nối A90 qua Tailscale

1. Cài Tailscale trên A90 và điện thoại chính từ nguồn chính thức, đăng nhập chung tailnet; nếu không có Google Play/Google login, dùng luồng đăng nhập khác/QR được Tailscale hỗ trợ. Bật nhận kết nối đến trên A90. Kiểm tra IP A90 trong ứng dụng; không mở port modem.
2. Thử SSH đến Termux qua IP Tailscale trên cổng 8022. Kiểm soát tailnet ACL chỉ cho thiết bị cá nhân truy cập A90/port cần thiết. Không công khai API.
3. Cách trực tiếp HTTPS: tạo chứng chỉ tự ký có SAN đúng IP. Trên A90 chạy:
```bash
cd ~/tft-remote
bash scripts/create-research-cert.sh A90_TAILSCALE_IPV4
bash scripts/start-research-termux.sh --host 127.0.0.1 \
  --cert "$HOME/.config/tft-research/server.pem" \
  --key "$HOME/.config/tft-research/server.key"
```
Nếu Android Tailscale chuyển kết nối đến localhost, có thể thử IP tailnet trực tiếp với port 8766. Nếu ROM có interface Tailscale bind được, dùng `--host A90_TAILSCALE_IPV4` cùng cert/key. Trong proot dùng đường dẫn `/config/server.pem`, `/config/server.key`. Cần xác minh từ điện thoại khác trên tailnet; hiện chưa có A90 trong Cloud để test định tuyến thực tế. Không đổi bind thành 0.0.0.0.
4. Mở Android tab **AI Server → Thêm**: tên A90, IP tailnet, port 8766, token lấy trực tiếp từ tệp private trên A90, bật HTTPS, nhập fingerprint SHA-256 được script hiển thị. Fingerprint là chứng chỉ công khai, không phải private key. App vẫn xác minh SAN IP/hostname và ngày hiệu lực; không tự chấp nhận fingerprint mới. Nếu cert hết hạn hoặc IP đổi, quản trị viên tạo cert mới và nhập fingerprint mới đã kiểm tra.

**Fallback ổn định cho A90 nếu inbound trực tiếp không hoạt động:** giữ backend HTTP trên localhost, bật SSH trong Termux A90 (8022), ở Termux trên điện thoại chính:
```bash
ssh -N -L 8766:127.0.0.1:8766 -p 8022 USER@A90_TAILSCALE_IPV4
```
Giữ phiên SSH trong tmux. Android app chọn host `127.0.0.1`, port 8766, HTTPS tắt, token. HTTP chỉ tồn tại trên loopback của hai thiết bị, dữ liệu giữa chúng đi trong SSH/Tailscale. Với backend HTTPS, dùng host localhost + cert fingerprint + HTTPS bật. SSH yêu cầu kiểm tra host key; không vô hiệu hóa kiểm tra host key.

## B. Ubuntu 24.04 Mini PC (khi mua được)

```bash
git clone -b research-lab/remote-server https://github.com/Hung25/tft-ai-voice-coach.git ~/tft-remote
cd ~/tft-remote
sudo bash scripts/install-research-ubuntu.sh
sudo systemctl status tft-research
sudo journalctl -u tft-research -f
```

Script cài Python/venv/OpenSSL, tạo user riêng `tft-research`, token private một lần, staging source + dependencies + tests, chỉ activate release mới sau test đạt, enable systemd. Data mặc định `/var/lib/tft-research/data`, token `/etc/tft-research/tokens`. Script không tự sửa firewall/ACL hoặc đăng nhập Tailscale thay bạn.

Cài Tailscale theo hướng dẫn chính thức dành cho Ubuntu 24.04:
- https://tailscale.com/docs/install/linux
- https://tailscale.com/docs/features/tailscale-serve
- https://tailscale.com/docs/reference/tailscale-cli/serve

Sau khi cài và đăng nhập:
```bash
sudo tailscale up
sudo tailscale serve --bg http://127.0.0.1:8766
tailscale serve status
```
Bật HTTPS certificates / MagicDNS trên tailnet khi được yêu cầu. Dùng hostname HTTPS hiện trong `tailscale serve status`, port 443, fingerprint để trống (HTTPS certificate được kiểm tra bằng trust store hệ thống). Tailscale Serve chỉ trong tailnet; không dùng Funnel. Tạo ACL chỉ cho thiết bị được phép truy cập dịch vụ. Mỗi thiết bị dùng token riêng để thu hồi độc lập (sửa file rồi restart); kết nối token cũ sẽ bị ngắt khi restart.

### Chuyển dữ liệu A90 → Mini PC / HDD

Dừng backend A90 có chủ ý để đóng SQLite WAL và ghi checkpoint. **Không sao chép trong khi trainer ghi.** Dừng backend Ubuntu nếu đã bật. Sao lưu data Ubuntu trước nếu có; chuyển thư mục data từ A90 qua SSH/SCP vào một thư mục staging trên Ubuntu, kiểm tra file `policy.json`, `job.json`, `versions/`, `history.sqlite3`. Sau đó quản trị viên thay data đích bằng bản đã xác minh, gán owner `tft-research:tft-research` và mode private. Không chép file `worker.lock` hay token cũ nếu muốn rotation; tạo token Mini PC mới. Start service. Check status episode/chosen model và history trước khi xóa dữ liệu A90. Training đang running sẽ tiếp tục theo target cũ. Nếu chỉ có checkpoint CLI v0.1, copy `research_lab/runs/policy.json` vào data directory khi backend **chưa từng chạy** hoặc đã backup/dừng; tránh ghi đè model đang hoạt động.

SSD phù hợp OS, model và SQLite đang hoạt động; HDD bổ sung cho archive/replay. Nếu cần chuyển data path sang HDD, sử dụng systemd override cho ExecStart/ReadWritePaths và mount ổ trước khi chạy service. Giữ backup ngoài Git.

## C. Android Release

Tab **AI Server** đã được nối vào navigation hiện có (không thay Voice Coach). Lưu tối đa 20 profile mã hóa Android Keystore; token bị loại khỏi backup. Có Online/Offline, RTT, CPU/RAM/temp/disk, model, inference, training dashboard, Start/Pause/Resume/Stop, history Top4 và log. Form gửi state mô phỏng thật đến API. WebSocket status reconnect với backoff, REST poll fallback và RTT; khi rời màn hình/app background thì ngừng polling/WS. POST không tự retry để tránh gửi training trùng khi mất mạng; refresh status trước khi thử lại.

App vẫn dùng release signing theo `keystore.properties` của bạn. Build cục bộ trên A90 theo quy trình cũ (cần keystore hiện có để update APK đang cài):
```bash
cd ~/tft-remote
# Cấu hình/chép keystore bằng quy trình private hiện tại, KHÔNG commit.
bash scripts/build-release-local.sh
```
Cloud không có private signing key của bạn. Không dùng APK ký bởi key test để thay thế app đã cài.

## D. Telegram (bot hiện tại, không tạo poller thứ hai)

Plugin adapter: `research_lab/remote/telegram_bridge.py`. Chỉ nhận message private với **cả chat ID và sender ID** đã allowlist. Không chạy shell từ nội dung chat, không gửi token ra Telegram. Dùng loopback API; khi backend HTTPS tự ký, cấu hình CA file đúng SAN localhost.

Trong cấu hình môi trường riêng của bot (không commit):
```bash
export PYTHONPATH="$HOME/tft-remote:${PYTHONPATH:-}"
export TFT_TELEGRAM_CHAT_ID=YOUR_PRIVATE_CHAT_ID
export TFT_TELEGRAM_USER_ID=YOUR_TELEGRAM_USER_ID
export TFT_TELEGRAM_API_TOKEN_FILE="$HOME/.config/tft-research/tokens"
export TFT_REMOTE_URL=http://127.0.0.1:8766
# Nếu dùng HTTPS tự ký:
# export TFT_REMOTE_URL=https://127.0.0.1:8766
# export TFT_REMOTE_CA_FILE="$HOME/.config/tft-research/server.pem"
```

Thêm vào **dispatcher hiện tại**, trước fallback lệnh không biết (pseudocode adapter; dùng hàm gửi tin thực tế của bot):
```python
from research_lab.remote.telegram_bridge import handle_from_env

response = handle_from_env(update_dict)  # Telegram Bot API update đã nhận
if response is not None:
    send_message(update_dict["message"]["chat"]["id"], response)
    return
```
Nếu bot async, gọi `await asyncio.to_thread(handle_from_env, update_dict)` để không khóa event loop. Adapter trả chuỗi, không tự gửi Telegram, không lấy bot token. Lệnh:
- `/research_help`, `/research_status`, `/research_version`
- `/research_train 1000`, `/research_pause`, `/research_resume`, `/research_stop`
- `/research_models`, `/research_history`, `/research_logs`

**Cập nhật từ Telegram (opt-in):** sau khi gắn adapter vào bot, đặt thêm `TFT_RESEARCH_ALLOW_UPDATE=1` và `TFT_RESEARCH_UPDATE_REPO=$HOME/tft-remote` trong cấu hình private của bot. Hai lệnh chính xác `/research_update`, `/research_update_status` khởi chạy updater cố định và theo dõi kết quả; không truyền tham số shell từ chat. Updater có lock và chỉ test/fast-forward source; không tự restart backend đang phục vụ người dùng. Lệnh này không hoạt động nếu không bật opt-in.

Cập nhật source an toàn trên A90 với `bash scripts/update-research-termux.sh` (fast-forward đúng branch, test bản staging trước khi advance; cần restart backend). Nếu cài đặt `TFT_TELEGRAM_BOT_TOKEN_FILE` trỏ tới file bot token mode 0600 có sẵn và `TFT_TELEGRAM_CHAT_ID`, script tự gửi thông báo Telegram sau khi cập nhật/test đạt. Không tạo poller khác hoặc sao chép token vào repo; chưa nối adapter vào bot A90 đang chạy vì code/SSH chưa có trong Cloud.

## E. API v1 (Bearer token mọi endpoint)

| Method | Endpoint | Nội dung |
|---|---|---|
| GET | /v1/health | Version và readiness |
| GET | /v1/status | Metrics, model, training, checkpoint, inference |
| POST | /v1/infer | state mô phỏng + seed → action hợp lệ |
| POST | /v1/training/start | episodes 1–100.000, evaluation_seed |
| POST | /v1/training/pause, resume, stop | điều khiển trạng thái, checkpoint |
| GET | /v1/models | latest và phiên bản snapshot |
| POST | /v1/models/{id}/activate | chọn model trả inference |
| GET | /v1/history?limit=20 | báo cáo so sánh learned/random/heuristic |
| GET | /v1/logs?limit=30 | log không chứa token |
| GET | /v1/inferences?limit=20 | observation/decision log có giới hạn |
| WS | /v1/ws | bearer trong Authorization header, frame JSON type=status mỗi 2 giây |

Request inference:
```json
{"state":{"round":3,"hp":40,"credits":8,"units":2,"capacity":3,"power":10,"offer":4,"relative_power":0.0,"alive":8},"seed":0}
```
Lỗi: 401 token thiếu/sai, 409 trạng thái job không cho phép, 413 body quá lớn, 422 dữ liệu không hợp lệ, 429 slot inference bận. Không có API upload model tùy ý, path tùy ý, chạy command hay thao tác game. Token chỉ gửi header, không query URL.

## F. Học từ replay lịch sử độc lập

Dùng trace original arena v0.1 của chính dự án; không coi inference log không có phần thưởng là dữ liệu huấn luyện. Chỉ nhập replay đáng tin, hoàn chỉnh, đúng ruleset, action hợp lệ; offline training propagates terminal placement reward theo Q-learning, không tăng bộ đếm self-play episode.

```bash
python3 -m research_lab replay --model research_lab/runs/policy.json --out research_lab/runs/replay.json
python3 -m research_lab.remote.offline --replay research_lab/runs/replay.json \
    --base research_lab/runs/policy.json --output research_lab/runs/offline-model.json --passes 3
# Khi backend đã STOP, đăng ký model offline (có thể chọn qua tab Models sau khi khởi động):
python3 -m research_lab.remote.import_model --source research_lab/runs/offline-model.json \
    --data-dir "$HOME/.local/share/tft-research"
```

Model offline cần benchmark riêng; không khẳng định vượt heuristic hoặc đạt Thách Đấu chỉ từ một replay. Mục tiêu dài hạn vẫn đo trên nhiều seed và bộ tình huống được phép sử dụng.

## G. Kiểm thử

```bash
python3 -m pip install -r research_lab/remote/requirements-test.txt
python3 -m unittest discover -s research_lab/tests -v
./gradlew :app:testReleaseUnitTest :app:assembleRelease
```

Python test bao gồm suite v0.1, auth, strict validation, model, inference, pause/resume/stop, ưu tiên inference, storage lock, offline import, Telegram allowlist, WebSocket reconnect và **process TLS thực + kill/restart checkpoint**. Android test dùng MockWebServer cho profile/TLS policy, bearer header, HTTP lỗi và WebSocket reconnect. Thông tin build thực tế xem báo cáo kiểm thử trên branch.

Chưa kiểm chứng thiết bị thật: A90 native/proot + Tailscale inbound qua 4G/5G, Mini PC Ubuntu/systemd, và performance/thermal trên hai phần cứng. Môi trường nghiên cứu là abstraction nguyên bản, không vận hành TFT thật.

### Smoke benchmark API (Cloud)

Tiếp tục checkpoint 5.000 trận từ v0.1 bằng API đến 5.500, 30 yêu cầu inference HTTPS thật trong lúc trainer chạy. Median compute 0,086 ms, p95 0,183 ms; RTT TLS loopback median 7,237 ms, p95 13,456 ms. Quan sát được `waiting_inference`. Benchmark seed 2031, 100 trận mỗi chính sách: learned Top4 66%, random 4%, heuristic 84%. Khác seed và sample size v0.1: không kết luận cải thiện tổng quát. Xem [remote-cloud-smoke.json](benchmarks/remote-cloud-smoke.json). Không phải số đo đường truyền 4G/5G hoặc thiết bị A90/Mini PC.
