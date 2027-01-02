# Data Hub v0.3 — Deep research: 3 nguồn dữ liệu

Ngày kiểm tra: 2027-01-02 (VN). Phạm vi: offline nghiên cứu độc lập, không
điều khiển game thật; không tái tạo tài sản hoặc luật game proprietary. Mục tiêu
là kho bằng chứng có nguồn, giới hạn, phiên bản, khả năng tái lập và model
nhẹ trên CPU. Không tuyên bố "1000%" đúng hoặc AI đã đạt Thách Đấu.

## 1. RIleyyu1/TFT (GitHub)

- [Repo](https://github.com/RIleyyu1/TFT), [README data](https://github.com/RIleyyu1/TFT/blob/main/TFTdata/README.md).
- GitHub repository metadata license=null, không tìm thấy LICENSE trong cây.
  Repo mô tả dùng Riot TFT API, NA seed Master/GM/Challenger. Điều này không
  đồng nghĩa tất cả 7.986 người chơi đều đã xác minh rank cao.
- Đã đọc hai CSV **thực** qua GitHub connector, đối chiếu Git blob SHA với tree,
  chạy audit Python trong Cloud; các bản sao raw tạm đã xóa. Chỉ commit thống kê
  tổng hợp, không commit PUUID, match ID, board/item assets, CSV thô hay code
  của nguồn. Chưa huấn luyện weight từ nguồn chưa rõ quyền. Xem
  [riley-source-audit.json](benchmarks/riley-source-audit.json) và
  [source_catalog.json](datahub/source_catalog.json).
- Time range UTC 2026-02-06 18:35:54.983 tới 2026-03-05 00:26:44.365.
- 1.000 unique matches, 7.986 player rows, 7.986 keys unique,
  998 complete lobby, 2 lobby chỉ một người, 0 orphan/duplicate/placement
  ngoài 1–8. 7.984 player rows thuộc các lobby đầy đủ.
- Set 16: 999 lobbies (997 đủ). Set 4: 1 lobby đủ; lý do khác set chưa xác minh.
  16.3: 241 matches, 16.4: 686, 16.5: 73. Có 7 exact build strings, nên không
  chỉ dùng prefix patch. Nguồn không có queue_id trong bảng matches.csv:
  không xác minh tất cả là cùng mode bằng CSV này.
- `matches.csv` gồm ID, timestamp, duration, game_version, set number.
  `participants.csv` gồm ID trận, PUUID, placement, level, last_round,
  time_eliminated, players_eliminated, total_damage_to_players, gold_left.
  Đó là **số liệu cuối trận**, không phải trạng thái tại round.
- README mô tả 70.414 unit rows, 88.317 trait rows; hai file rất lớn
  chưa đọc/kiểm chứng row count độc lập. Tree cho thấy `augments.csv` chỉ
  1 byte (newline). File frontend/data và TFTdata/data/processed có Git blob SHA
  giống nhau, nên là bản sao, không phải dữ liệu bổ sung.
- Final level, chỉ 997 complete lobbies Set 16: cấp 7: 22/274 Top4 (8.03%),
  cấp 8: 564/2.562 (22.01%), cấp 9: 2.555/4.122 (61.98%), cấp 10:
  839/909 (92.30%). Đây là mô tả, có survivorship, rank/skill, lobby,
  duration confounding; tuyệt đối không suy ra lên cấp gây thắng. Toàn bộ
  complete lobby có Top4 baseline đúng 50% theo cấu trúc.

## 2. Kaggle Team Fight Tactics matches — Teck Meng Wong

[Dataset](https://www.kaggle.com/datasets/teckmengwong/team-fight-tactics-matches);
[repo tác giả](https://github.com/furyhawk/tftchamp).

Đã mở Data Card thật bằng trình duyệt sau khi web search không đọc được
metadata. Trang hiển thị v26, cập nhật 14/12/2022 18:08:30 GMT+7, 347.73 MB,
20 files, summary 5.116 columns (không khẳng định mỗi file có 5.116 cột).
Publisher ghi CC0 Public Domain; code repo tác giả MIT, không tự động áp dụng
cho toàn bộ dữ liệu Riot hoặc asset. Cần review quyền gốc/purpose trước
training. Không tải `en_us.json` chứa asset descriptions. Không tải game assets.

Danh sách CSV thể hiện NA1/EUW1/KR/OC1, challenger/grandmaster/master, version
12.12.450.4196, 12.13.453.3037, 12.14.455.6722, 12.23.483.5208. Những file cùng
build có date suffix và file tổng hợp có thể chồng nhau. Chưa được đọc raw
CSV từ Kaggle: preview không mở được (browser tool timeout); GitHub companion
raw CSV >10 MB cũng không truy xuất được qua connector. Chưa xác minh tổng
số unique matches hoặc rows; không đưa ra con số giả.

Tác giả mô tả bảng wide: match_id và placement (nhãn); augment0–2,
trait columns dạng Set7_*, unit columns dạng TFT7_*, item columns theo unit.
Các ví dụ tài liệu không phải header được kiểm chứng của từng file. Adapter
nhận diện regex, báo column không nhận diện và từ chối tập không có đủ feature
groups; cần kiểm tra sparse encoding (blank = absent hay missing) trước học.

Đã đọc trực tiếp thêm file **thống kê dẫn xuất** trong repo tác giả
`backend/pipeline/assets/euw1_masters_12.23.483.5208_2022-12-07_augment0_ranking.csv`
(hash trong catalog). Có 236 nhóm, tổng Value_Count=7168 (không khẳng định
player rows unique), 121 nhóm dưới 20, 192 dưới 50, chỉ 13 nhóm ≥100,
min/max count=1/172. Weighted average placement ~4.50038. Không xếp hạng
lõi theo nhóm ít mẫu; dùng confidence interval/shrinkage và phân nhóm
theo build + bối cảnh. Đây không phải kết quả audit raw Kaggle.

**Giá trị:** học kỹ thuật biến dữ liệu wide thành feature, kiểm định mô hình,
đánh giá bối cảnh patch cũ và vấn đề chọn mẫu; không coi kết quả 2022 là meta 2027.

## 3. Gameplay video được phép sử dụng

- Chưa có video do bạn upload, hoặc nguồn full gameplay có quyền huấn luyện
  được xác minh độc lập. Không tự tải YouTube/Twitch, video có nhạc hoặc video
  chỉ ghi license của nhạc. Không coi public video là training consent.
- Đã tìm thấy [Roboflow RF100 team-fight-tactics](https://universe.roboflow.com/roboflow-100/team-fight-tactics)
  trang ghi CC BY 4.0, nhưng đây là bộ **object detection ảnh**, không phải
  chuỗi hành động/placement. Chưa tải, chưa xác minh quyền gốc với tài sản
  game. Không dùng ảnh đó để tái tạo game.
- Nguồn ưu tiên: bản ghi gameplay của chính bạn (kiểm tra phạm vi quyền sử dụng)
  hoặc creator cấp phép rõ cho nghiên cứu/ML, file local không có nhạc cần xử lý.
  Lưu creator/source URL, permission evidence, checksum, patch, layout,
  original-match-group, outcome nếu có video kết thúc. Không lưu danh tính
  người chơi không cần thiết hoặc camera/chat.
- Video Learning v0.2.1 hiện lấy HP/gold/level, OCR hai chế độ kiểm tra
  bất đồng, dùng nhãn người xác minh. Video mẫu gốc 35/36 data cells đúng và
  một bị reject. Chưa chứng minh trên gameplay thật.
- Giai đoạn tới: label hành động *trước/sau* theo mốc thời gian, xác định
  khi cắt/jump, annotate mục tiêu kinh tế/board abstract và placement end nếu
  đáng tin. Không giả nhãn khi mất HUD/không thấy thao tác. Video cắt từ cùng
  trận phải thuộc cùng train/test group (SHA file chỉ chống trùng y hệt).
  Cần giữ lại video độc lập để đánh giá accuracy từng action, confusion,
  coverage OCR và khả năng generalize theo patch; không quy đổi accuracy thành rank.
- Video Data Hub hiện audit reports cục bộ với số đoạn OCR đủ và nhãn reviewed,
  kiểm tra trùng source SHA. Learner video hiện có vẫn độc lập.

## 4. Hệ thống chạy local thực tế

```bash
cd ~/tft-remote
python3 -m research_lab.datahub sources
python3 -m research_lab.datahub insights
```

Source catalog/knowledge_notes JSON có provenance và giới hạn từng nhận định.
Chỉ ghi dữ liệu đã kiểm chứng. Không nối thẳng vào Q-table v0.2 hoặc dùng
outcome model làm policy. Không thêm API live-game.

### Audit tệp local

```bash
python3 -m research_lab.datahub audit-riley --matches /path/matches.csv \
  --participants /path/participants.csv --output /private/riley-audit.json
python3 -m research_lab.datahub audit-kaggle --csv /private/kaggle/*_matches.csv \
  --output /private/kaggle-audit.json
python3 -m research_lab.datahub audit-video --reports /private/video/reports/*.json
```

Audit chỉ trả thống kê, không copy hoặc công khai raw data. Riley parser kiểm
tra duplicate, orphan, invalid, exact set/build, complete lobby và level
theo set. Kaggle parser đọc CSV theo hàng, nhận diện metadata từ filename
được xác minh (region/tier/build/date), loại trùng exact row theo match+placement,
quarantine conflict/mixed build/incomplete lobby. Cột lạ phải được xem trước,
không giả định tất cả đều hợp chuẩn. Giới hạn local 512 MiB/file, 100 CSV,
500.000 dòng, tối đa 12.000 cột. Trên A90 nên audit một build nhỏ/lượt;
không chạy song song build APK/training self-play. Dataset có thể dùng HDD trên
Mini PC. Không tải URL tùy ý hoặc giải ZIP tự động.

### Huấn luyện model outcome độc lập (Kaggle)

Chỉ khởi chạy sau khi có CSV **được phép dùng cho training**, đã xác minh
encoding. Tạo private rights manifest theo `datahub/rights.example.json`
(default false), điền bằng chứng cụ thể từ người có quyền, gồm quyền upstream,
và xác minh SHA-256. Không tự đặt true chỉ vì data card CC0 hoặc repo public.

```bash
python3 -m research_lab.datahub hash-files /private/kaggle/*_matches.csv
# Điền kết quả file hashes và evidence vào rights.json sau khi quyền được xác minh.
chmod 600 /private/rights.json
python3 -m research_lab.datahub learn-kaggle --csv /private/kaggle/*_matches.csv \
  --manifest /private/rights.json --build 12.12.450.4196 \
  --output /private/model-retrospective.json
```

CPU logistic regression Python stdlib, 5 numeric aggregate features final board
(số unit, unit upgraded, item slots, active traits, augment count); không asset
names/IDs, không nhập rank vào feature. Nhãn Top4 vs bottom4. Chỉ train exact
build, ≥10 complete feature-ready lobbies; split whole match IDs (fixed seed);
report accuracy, Brier, baseline 50% và 0.25. Group split **không phải**
chronological split vì Kaggle wide thiếu timestamp xác minh từng trận.
Terminal features vẫn có end-of-game bias. 10 lobbies chỉ là giới hạn
kỹ thuật tối thiểu, không đủ cho nghiên cứu nghiêm túc; target nhiều lobby
độc lập, kiểm tra nhiều seed và test ngoài thời gian/khu vực khi có dữ liệu.
Model không đưa ra action, không tự nhập Q-learning hoặc video classifier.

### Telegram

Menu /research → Kho dữ liệu: xem danh mục nguồn, báo cáo audit và tóm tắt
kiến thức. Giữ menu cũ và bot allowlist. Không tự fetch hoặc train từ Telegram
cho đến khi có quyền, CSV và xác minh tại chỗ. Dispatcher vẫn cần tích hợp
như VIDEO_LEARNING.md; chưa kết nối bot/A90 thật. Android không thay.

## 5. Chất lượng nghiên cứu và bước tiếp theo

- Mỗi nguồn phải có quyền sử dụng, version và fingerprint; audit license
  không đồng nghĩa người đăng sở hữu mọi quyền upstream. Tham khảo
  https://developer.riotgames.com/docs/tft và https://developer.riotgames.com/terms.
- Tách supervised terminal outcomes (Kaggle), video action labels (video),
  và abstract RL (arena). Không dùng dữ liệu kết quả cuối trận làm state
  giả trước khi ra quyết định; không trộn v2022 và v2026/2027 để đo meta.
- Thử baseline đơn giản, kiểm tra calibration, uncertainty/sample count,
  group leakage, class balance, patch shift và evaluation reproducibility.
- **Đã chạy thật:** Python audit 1.000/7.986 RIleyyu1, Kaggle metadata và
  companion aggregate audit; synthetic wide ingest/dedup/rights gate và
  CPU model train/test; dữ liệu test tạo mới, không dùng raw source
  chưa được phép hoặc giả dạng trận Thách Đấu.
- **Còn thiếu:** raw Kaggle (download/kiểm tra quyền), unit/trait/augment
  data có phép, gameplay video có phép, calibration thực tế, dữ liệu patch
  hiện tại, liên kết trajectory/reward, đánh giá trên A90/mini PC.

### Cloud validation 2027-01-02

- `python3 -m unittest discover -s research_lab/tests -v`: 44/44 passed
  (37 existing + 7 new); no failures/skips.
- Two public source CSV Git blob SHAs independently matched the repository
  before running local audit. Aggregate output in benchmarks only.
- Synthetic smoke: 40 independent generated lobbies; 32 train, 8 held-out,
  256/64 rows. Deliberately separable feature-label relation; accuracy 1.0,
  Brier 0.030524. See [datahub-synthetic-smoke.json](benchmarks/datahub-synthetic-smoke.json).
  This establishes functionality, not TFT strength or real generalization.
- No raw gameplay or third-party CSV stored in the repository; no real-source
  weight trained without documented rights. No change to Android APK.
