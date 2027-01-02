# Video Learning Engine v0.1 + Telegram Research Menu (Remote Lab v0.2.1)

Mục tiêu: học offline từ video do bạn có quyền sử dụng. Đây là prototype chạy thật,
không tải YouTube/stream, không điều khiển game client, không sao chép tài sản game.
Không dùng API AI trả phí; không cần PyTorch, GPU hay OpenCV ở giai đoạn này.
Android/API v0.2.0 không đổi; module độc lập trên server.

## Luồng hoạt động

1. Video local → FFprobe kiểm tra metadata và FFmpeg lấy khung hình có giới hạn.
2. Tesseract OCR vùng nhỏ đã hiệu chỉnh: **HP, vàng, level**. Hai cách phân đoạn
   ký tự (PSM 7/8); nếu hai cách đủ confidence nhưng khác giá trị thì để null.
   Không suy đoán khi số không hợp lệ hoặc nhiều ký tự không rõ. Confidence không
   phải xác suất đúng; OCR vẫn có thể đọc sai.
3. So sánh hai mẫu: level tăng, vàng giảm, không đổi, hoặc có thay đổi.
   Đây chỉ là dấu hiệu, **không** chứng minh đã roll/mua tướng/ghép đồ. Mất vàng có
   thể vì nhiều nguyên nhân. Video cắt hoặc cảnh không phải HUD cần bỏ qua.
4. Bạn xác minh một hành động trong khoảng timestamp, qua Telegram hoặc CLI.
   Nhãn `hold, spend, level_up, reposition, other`. Nếu nhiều hành động, thiếu
   thông tin hoặc OCR sai, bỏ qua khoảng đó. Không có nhãn tự động.
5. Model categorical Naive Bayes học từ trạng thái **trước** hành động đã xác minh,
   chia theo khoảng HP/vàng/cấp. Dùng CPU rất nhẹ, model JSON, không pickle.
   Tách train/test theo SHA-256 toàn video, giữ patch riêng, báo accuracy nhãn
   trên video held-out và majority baseline. Clip cắt lại/encode lại từ cùng
   trận vẫn có thể rò rỉ dữ liệu: người nghiên cứu cần tách nguồn/trận từ đầu.
6. Kết quả là xác suất tương đối của các lớp hành động đã thấy, không phải đánh
   giá chiến thuật tối ưu, phần thưởng, hay rank Thách Đấu. Không nhập model này
   vào Q-table arena v0.2 (states/actions/rules khác nhau).

## Cài tools trên A90 / Ubuntu

Từ repo `~/tft-remote` sau khi cập nhật nhánh remote-server:

```bash
bash scripts/install-research-video.sh
```

Termux: FFmpeg, Tesseract và dữ liệu ngôn ngữ eng phải có sẵn cho ROM/ABI.
Nếu chạy AI qua Ubuntu proot, cài tools **bên trong proot** với script (user thường
trên Ubuntu hoặc root trong proot). Chưa test trên A90 thực tế; script không tạo
bot thứ hai hoặc tự bật download. Không thay đổi venv FastAPI.

Data riêng tư ngoài Git: mặc định `~/.local/share/tft-research-video`. Có thể trỏ
`TFT_RESEARCH_VIDEO_DIR` sang HDD khi có Mini PC; directory phải mode 0700, không
dùng symlink cho inbox/reports/models. Thư mục chứa `inbox/`, `reports/`,
`models/`, `calibration.json`, `job.json`. Không tự xóa video hay model.
Video lớn dùng SCP/Tailscale/SSH; không public upload endpoint.

## Hiệu chỉnh vùng đọc

Copy ví dụ sau khi hiểu tọa độ; **ví dụ chỉ khớp video số liệu tự tạo 640×240,
không phải vị trí HUD thật của TFT**.

```bash
cp research_lab/video/calibration.example.json ~/.local/share/tft-research-video/calibration.json
# Mở bằng nano, thay sửa patch, layout, regions theo video thực tế.
nano ~/.local/share/tft-research-video/calibration.json
```

Mỗi region là `[x/width, y/height, roi_width/width, roi_height/height]` với góc
trái trên của video là (0,0). Lấy ảnh tĩnh đúng layout, đo pixel các ô HP/vàng/cấp,
để đủ số và ít nền/biểu tượng nhất. Ví dụ ở video 1920×1080, vùng minh họa x=100,
y=50, w=120, h=40 → x=0.05208, y=0.04630, w=0.06250, h=0.03704 (không phải
tọa độ HUD TFT). Tạo calibration khác khi đổi UI/layout/patch; crop/rotation/
letterbox làm ROI thay đổi. Code không auto nhận diện tướng, trang bị, shop, lõi,
đội hình hoặc ý đồ của người chơi.

## CLI thực tế

```bash
D="$HOME/.local/share/tft-research-video"
python3 -m research_lab.video analyze --video "$D/inbox/clip.mp4" \
  --calibration "$D/calibration.json" --output "$D/reports/clip.json" \
  --interval 5 --max-samples 180
# Xem report, xem lại đoạn giữa timestamp trước đó và timestamp được chọn.
python3 -m research_lab.video review --report "$D/reports/clip.json" \
  --timestamp-ms 5000 --label spend
# Cần ≥2 video khác SHA, nhãn xác minh và ≥2 lớp trong nhóm train.
python3 -m research_lab.video train --reports "$D/reports/"*.json \
  --patch YOUR_PATCH --output "$D/models/model-001.json"
python3 -m research_lab.video predict --model "$D/models/model-001.json" \
  --hp 82 --gold 40 --level 4
```

Video local MP4/MOV/MKV/WebM, tối đa 2 GiB, thời lượng 2 giờ, resolution 4K.
Ưu tiên clip 720p/1080p ngắn trên A90. Sampling bước tối thiểu 1 giây, mặc định
5 giây, tự tăng bước để phủ toàn clip và giữ trần số mẫu (CLI 360; Telegram 180).
Một mẫu có 3 vùng, mỗi vùng decode và OCR có timeout, FFmpeg/Tesseract giới hạn
thread; bỏ audio và subtitle. Chạy background nice +10 từ bot, tối đa 1 video job.
Trước khi start từ bot, kiểm tra backend không có job self-play chạy. Đây chưa
phải cơ chế scheduler chung: nếu sau đó khởi động self-play từ Android, hai tiến
trình vẫn có thể chạy đồng thời. Khi xử lý video nặng, nên pause self-play và tránh
build APK đồng thời trên A90. Job bị kill báo interrupted, phân tích lại toàn
clip chưa có report khi bấm lại. Không resume từng frame. JSON report/model hoàn
chỉnh ghi atomic; scan output không ghi đè. Không chạy CLI review/train đồng thời
với job video đang thao tác cùng kho.

## Telegram: một lệnh /research, menu 5 nhóm

Không đổi các lệnh /build, /status, /github hoặc lệnh research_* cũ. Bot hiện có
phải gọi adapter mới trước xử lý lệnh mặc định. **Không tạo poller khác.**

```python
from research_lab.remote.telegram_menu import dispatch
from research_lab.remote.telegram_bridge import handle_from_env

# call_bot(method, payload) = hàm gọi Telegram Bot API đã có của bot.
# Dùng plain text, truyền reply_markup JSON nguyên vẹn.
def on_update(update_dict):
    if dispatch(update_dict, call_bot):
        return
    response = handle_from_env(update_dict)
    if response is not None:
        call_bot("sendMessage", {
            "chat_id": update_dict["message"]["chat"]["id"],
            "text": response,
        })
        return
    # existing bot's own /status /build /github etc.
```

Với bot async, dùng `await asyncio.to_thread(dispatch, update_dict, sync_call_bot)`
hoặc wrapper thích hợp; không khóa event loop. Existing getUpdates/webhook phải
nhận cả `message` và `callback_query` (không bỏ các loại update bot cũ cần).
Adapter gọi answerCallbackQuery rồi editMessageText để giữ chat gọn; transport
có thể bỏ qua lỗi Telegram "message is not modified". Không parse Markdown/HTML
cho kết quả. Chỉ private chat ID + sender ID allowlist. Bắt đầu training, dừng,
update, phân tích/học video cần xác nhận một lần có hạn 2 phút. Xác minh nhãn
có nonce 5 phút, report hash kiểm tra trước ghi; token cũ dùng lại bị từ chối.
Menu xuất hiện không cần API online; thao tác điều khiển cần backend.

Khai báo trong config riêng của bot (trước hết giữ config v0.2 đã có):

```bash
export PYTHONPATH="$HOME/tft-remote:${PYTHONPATH:-}"
export TFT_RESEARCH_ALLOW_VIDEO=1
export TFT_RESEARCH_VIDEO_DIR="$HOME/.local/share/tft-research-video"
# Chỉ nếu muốn nhận video gửi qua Telegram: dùng token file PRIVATE có sẵn,
# không ghi token vào shell history/chat/Git.
# export TFT_TELEGRAM_BOT_TOKEN_FILE=/path/to/existing/private/token
```

Optional: gọn danh sách slash commands bằng `compact_commands(existing_commands)`
trong telegram_menu.py. Đọc getMyCommands ở scope đang dùng, truyền danh sách
hiện tại vào helper, kiểm tra danh sách trả về trước khi gọi setMyCommands với
**cùng scope/language**. Helper giữ nguyên command không liên quan Research,
chỉ thay các research_* bằng /research. Không tự thay đổi bot config.

- **Trạng thái:** CPU/RAM/model/training.
- **Huấn luyện:** 100/1.000/5.000 trận, pause/resume/stop.
- **Học từ video:** inbox, phân tích một file mới, tiến độ, xác minh từng
  khoảng có đủ số liệu, bỏ qua, học model và đánh giá.
- **Model & kết quả:** mô phỏng và video.
- **Hệ thống:** log, version, cập nhật source/test.

Để gửi video: gửi native video trong chat riêng với caption đúng `/research_video`.
Bot cần opt-in và token file private; chỉ chấp nhận upload có size rõ ràng,
tối đa 20.000.000 byte/video do giới hạn tải của Bot API thông thường
(https://core.telegram.org/bots/api#getfile). Không nhận URL, document hoặc video
không có caption; token không xuất hiện trong trả lời/log. Inbox upload có quota
250 MB/100 file; video dài dùng SCP trực tiếp. Telegram download lấy attachment
do bạn gửi qua Bot API chính thức, HTTPS không redirect, check kích thước,
ghi tạm và atomic rename; file chưa phân tích được giữ riêng. Bot cần internet
để gọi Telegram (AI video chạy local).

Nếu đã kết nối adapter v0.2, chỉ có thể cập nhật source v0.2.1 qua /research_update;
**vẫn cần thêm dispatch vào dispatcher và restart bot một lần**. Chưa biết code
bot thực tế nên không tuyên bố đã sửa hoặc gửi Telegram, cũng không tự thay
dispatcher. Xem `REMOTE_SERVER.md` phần Tailscale/update. Không đăng ký bot mới.

## Kiểm thử Cloud

```bash
python3 -m unittest discover -s research_lab/tests -v
# Optional, chỉ cho integration test: Pillow, FFmpeg, Tesseract, font DejaVuSans
python3 -m research_lab.video.smoke
```

Bài smoke tạo video số liệu độc lập bằng Pillow/FFmpeg, đọc bằng FFmpeg +
Tesseract thật, xác minh nhãn với ground truth của fixture, học và đánh giá
model tách theo SHA video. Không chứa gameplay, tài sản bản quyền hoặc âm thanh.
Số mẫu nhỏ không đại diện cho TFT, độ chính xác thực tế cần video có quyền sử
dụng và calibration đúng, kiểm tra theo trận/patch.

## Chưa triển khai

Nhận diện tướng/trang bị/lõi và tracking bàn cờ, vision model nâng cao, phân
tích video tự động không cần xác minh, tự ra quyết định dựa vào video với reward,
kết hợp policy video với arena (cần bộ ánh xạ/validation riêng), dashboard video
Android, thiết bị thật A90/Mini PC, Telegram bot thật. Không huấn luyện model
tự động chạy trong rank thật. Bản này không thay file Android nên không cần
build APK mới.

Kết quả Cloud v0.2.1:
- 37/37 Python tests đạt, gồm 25 test v0.2 giữ nguyên và 12 test mới. Kiểm
  tra OCR/confidence, dữ liệu/nhãn, split video, lưu model, phân quyền chat/callback,
  xác nhận một lần/cancel, danh sách command, download mock, giới hạn file,
  review và worker subprocess/lock.
- Smoke FFmpeg/Tesseract thực 3 video tổng hợp 4 giây: 35/36 ô số đúng, 0 ô
  số sai được chấp nhận, 1 ô không chắc bị loại. Model huấn luyện 6 nhãn từ 2
  video; 1 nhãn test từ video còn lại. Accuracy fixture 1/1, **không có ý nghĩa
  thống kê về gameplay**. Xem [video-cloud-smoke.json](benchmarks/video-cloud-smoke.json).
- Chưa gửi Telegram thật/cache video thật; giao tiếp upload/API Telegram được test
  bằng mock. Không thay Android, version APK 1.0.7 và nhánh main không đổi.
