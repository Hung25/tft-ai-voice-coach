# TFT AI Research Lab — v0.1

Nền tảng nghiên cứu AI chiến thuật tự chơi và tự học, hướng tới chất lượng ra quyết định ở trình độ Thách Đấu trong dài hạn.

**Phạm vi v0.1:** mô phỏng chiến thuật trừu tượng do dự án tự thiết kế. Không phải bản sao TFT, không chứa dữ liệu/tài sản trò chơi, không can thiệp client, không đọc bộ nhớ và không điều khiển trận đấu thật. Android Voice Coach hiện tại vẫn hoạt động độc lập. Kết quả dưới đây không phải rank TFT thực.

## Kiến trúc

| Module | Chức năng |
| --- | --- |
| `arena.py` | 8 đối thủ, quyết định đồng thời, kinh tế, sức mạnh, mở rộng đội, đấu cặp ngẫu nhiên, xếp hạng 1–8 |
| `policy.py` | Q-learning dạng bảng; hàng động tác hợp lệ; chính sách ngẫu nhiên và chiến thuật viết tay |
| `experiment.py` | Self-play hỗn hợp, cập nhật sau từng vòng, benchmark seed tách riêng, replay |
| `checkpoint.py` | JSON có version, kiểm tra dữ liệu, ghi nguyên tử và tiếp tục training |
| `__main__.py` | Worker CLI cho Cloud và Termux |
| `server.py` | HTTP monitor chỉ đọc tại localhost |

Mỗi người chơi có HP, tín dụng, giới hạn đơn vị và sức mạnh tổng hợp. AI chọn tiết kiệm, tuyển thêm đơn vị, cải thiện sức mạnh hoặc mở rộng giới hạn. Đây là abstraction cho các quyết định đánh đổi tài nguyên, không tái hiện luật TFT.

Mỗi trận training gồm 4 agent cùng Q-table (self-play), 2 đối thủ ngẫu nhiên, 2 đối thủ heuristic. Q-learning sử dụng epsilon-greedy, alpha 0.15, gamma 0.98, phần thưởng cuối trận quy đổi tuyến tính từ +1 (hạng 1) đến -1 (hạng 8). Với trạng thái chưa từng gặp, agent dùng fallback heuristic. Training và evaluation dùng các domain seed khác nhau; evaluation không cập nhật Q-table.

## Chạy trên Cloud / Linux / Termux

Yêu cầu Python 3.10+ và Git; không cần pip, GPU, LLM hoặc API key. Thực hiện từ thư mục gốc repo.

```bash
python3 -m unittest discover -s research_lab/tests -v
python3 -m research_lab train --episodes 1000 --seed 42
python3 -m research_lab status
python3 -m research_lab evaluate --games 500 --seed 2027
python3 -m research_lab replay --seed 2027 --episode 0

# Huấn luyện tiếp từ checkpoint (episodes là số trận bổ sung)
python3 -m research_lab train --resume --episodes 4000
```

Mặc định checkpoint nằm tại `research_lab/runs/policy.json`, đánh giá tại `report.json`, trace từng vòng tại `replay.json` trong cùng thư mục. `runs/` bị Git bỏ qua; không commit model đang thay đổi. Dùng `--model`, `--report`, `--out` cho các thí nghiệm khác. Không chạy đồng thời nhiều trainer ghi cùng một đường dẫn model.

Checkpoint được cập nhật mỗi 100 trận mặc định. Ctrl+C giữ checkpoint cuối đã ghi; dùng `--resume` để tiếp tục, không đổi seed. Để so sánh khách quan, dùng seed evaluation chưa từng được dùng để chọn mô hình khi chốt kết quả chính thức.

## Samsung A90 (Termux) — worker và monitor

Dùng repo clone riêng để không ảnh hưởng server build APK hiện tại.

```bash
pkg update
pkg install python git tmux
git clone -b research-lab/v0.1 https://github.com/Hung25/tft-ai-voice-coach.git ~/tft-research
cd ~/tft-research
python3 -m unittest discover -s research_lab/tests -v
tmux new -s tft-research
# Bắt đầu vừa phải, có thể dừng bằng Ctrl+C
python3 -m research_lab train --episodes 1000 --seed 42 --checkpoint-every 100
python3 -m research_lab evaluate --games 500 --seed 2027
```

Để tách tmux: Ctrl+B, rồi D; vào lại: `tmux attach -t tft-research`. Khi repo được cập nhật, kiểm tra trạng thái Git trước rồi dùng `git pull --ff-only`.

Mở terminal/tmux window khác, từ cùng thư mục repo:

```bash
python3 -m research_lab serve --port 8765
```

HTTP monitor mặc định chỉ bind 127.0.0.1, không cung cấp endpoint điều khiển, chạy lệnh hay training từ xa. Dùng SSH tunnel sẵn có của A90 để xem từ máy khác, không mở port server trên Internet:

```bash
# Chạy trên thiết bị truy cập A90, điền user/IP Termux
ssh -N -L 8765:127.0.0.1:8765 -p 8022 USER@A90_IP
# Cửa sổ khác trên thiết bị truy cập
curl http://127.0.0.1:8765/health
curl http://127.0.0.1:8765/status
curl http://127.0.0.1:8765/report
```

`/status` phản ánh checkpoint đã ghi, `/report` phản ánh lần đánh giá cuối (có thể cũ hơn checkpoint). Nếu chưa có checkpoint/report thì endpoint tương ứng trả 404. Ưu tiên test từng đợt nhỏ trên A90, theo dõi nhiệt độ/RAM cùng quá trình Gradle; chưa đo hiệu năng hoặc mức tiêu thụ pin trực tiếp trên A90.

## Kết quả Cloud — mốc ban đầu

Python 3.12, training seed 42. Mỗi dòng đánh giá 500 trận độc lập với 4 đối thủ heuristic và 3 đối thủ random; cùng seed cho các chính sách trong một benchmark. Hạng trung bình thấp hơn là tốt hơn.

| Seed eval | Agent | Hạng TB | Top 4 | Top 1 |
| --- | --- | ---: | ---: | ---: |
| 2027 | Random | 6.390 | 3.8% | 0.0% |
| 2027 | AI sau 100 trận training | 6.516 | 4.0% | 0.0% |
| 2027 | AI sau 5.000 trận training | 4.328 | 45.2% | 7.6% |
| 2027 | Heuristic | 3.036 | 79.6% | 19.2% |
| 2028 | Random | 6.460 | 2.0% | 0.2% |
| 2028 | AI sau 5.000 trận training | 4.264 | 45.2% | 6.8% |
| 2028 | Heuristic | 2.984 | 80.0% | 21.8% |

Dữ liệu chi tiết: [benchmarks/](benchmarks/). Model sau 5.000 trận có 1.841 trạng thái Q-table, khoảng 133 KiB. AI đã tiến bộ so với 100 trận và vượt random, nhưng chưa vượt heuristic. Chỉ một training seed, hai evaluation seed; không khẳng định khả năng tổng quát hóa hay trình độ Thách Đấu.

12 unit/integration tests kiểm tra luật, xếp hạng, seed, learning update, checkpoint/resume, benchmark không học, replay, CLI và HTTP monitor. Không chạy Android build/test vì module mới không phụ thuộc Android.

## Roadmap nghiên cứu

1. **v0.1 — nền móng:** môi trường chiến thuật độc lập, self-play, Q-learning, checkpoint, benchmark, replay, A90 worker.
2. **v0.2 — chất lượng học:** nhiều training seed, tập đối thủ cố định, champion/challenger policy snapshots, phân tích quyết định từ replay, so sánh heuristic và học tăng cường có khoảng tin cậy.
3. **v0.3 — độ sâu chiến thuật:** mở rộng môi trường nguyên bản với các thuộc tính đội hình, lựa chọn ngẫu nhiên, chi phí cơ hội và thay đổi cân bằng; thử các thuật toán nhẹ hơn hoặc mạnh hơn bằng benchmark.
4. **v0.4 — tích hợp nghiên cứu:** bảng điều khiển trong Android Voice Coach đọc kết quả tự học qua kênh local, không thao tác game thật; điều khiển job qua server cá nhân với xác thực khi cần.
5. **Dài hạn:** đánh giá bằng bộ tình huống được phép sử dụng và tiêu chí chuyên môn do người nghiên cứu xác định. Thách Đấu là mục tiêu nghiên cứu, không phải rank hiện tại hoặc bảo đảm kết quả.

Mốc chất lượng tiếp theo: agent phải vượt heuristic ổn định trên nhiều training/evaluation seed trước khi tuyên bố thành công của thuật toán.

## Remote AI Server (v0.2)

Tham khảo [Remote Server: Android, A90, Ubuntu và Telegram](REMOTE_SERVER.md). Worker CLI v0.1 vẫn độc lập; backend dùng data directory riêng để tránh tranh chấp khi training.

### Video Learning & Telegram Research Menu

[Hướng dẫn v0.2.1](VIDEO_LEARNING.md): đọc video local bằng FFmpeg/Tesseract, xác minh nhãn, học model nhẹ bằng CPU, và menu /research dạng nút bấm.

- [Data Hub v0.3 — nghiên cứu ba nguồn, audit dữ liệu và model CPU](DATA_HUB.md)
