"""Compact inline Telegram UI for an existing bot, without another poller.

Call dispatch(update, call_bot) before the existing command dispatcher. call_bot
is the bot's existing authenticated transport: method, JSON payload -> result.
"""
import os
from pathlib import Path
from secrets import token_urlsafe
from threading import Lock
from time import monotonic

from .telegram_bridge import handle_from_env, LocalApi
from .config import read_tokens

PREFIX = "rl:"
CONFIRMS = {
    "train100": ("Huấn luyện thêm 100 trận?", "/research_train 100", "training"),
    "train1000": ("Huấn luyện thêm 1.000 trận?", "/research_train 1000", "training"),
    "train5000": ("Huấn luyện thêm 5.000 trận?", "/research_train 5000", "training"),
    "stop": ("Dừng training và lưu checkpoint?", "/research_stop", "training"),
    "update": ("Cập nhật source và chạy test?", "/research_update", "system"),
    "analyze": ("Phân tích một video mới trong inbox?", "video:analyze", "video"),
    "learn": ("Huấn luyện model video từ nhãn đã xác minh?", "video:train", "video"),
}
COMMANDS = {
    "status": ("/research_status", "home"), "pause": ("/research_pause", "training"),
    "resume": ("/research_resume", "training"), "models": ("/research_models", "knowledge"),
    "history": ("/research_history", "knowledge"), "logs": ("/research_logs", "system"),
    "version": ("/research_version", "system"), "update_status": ("/research_update_status", "system"),
}
PAGES = {
    "home": ("🧠 TFT AI Research Lab", [
        [("📡 Trạng thái", "status"), ("🎮 Huấn luyện", "training")],
        [("🎬 Học từ video", "video"), ("📊 Model & kết quả", "knowledge")],
        [("📚 Kho dữ liệu", "datahub"), ("⚙️ Hệ thống", "system")]]),
    "training": ("🎮 Huấn luyện mô phỏng", [
        [("▶️ 100 trận", "train100"), ("▶️ 1.000 trận", "train1000")],
        [("▶️ 5.000 trận", "train5000")], [("⏸ Tạm dừng", "pause"), ("▶️ Tiếp tục", "resume")],
        [("⏹ Dừng & lưu", "stop"), ("📡 Trạng thái", "status")]]),
    "video": ("🎬 Video Learning\nGửi video do bạn có quyền sử dụng, caption /research_video (≤20 MB), hoặc SCP vào inbox. Cần hiệu chỉnh vùng đọc trước. AI gợi ý, bạn xác minh nhãn rồi mới học.", [
        [("📥 Tiến độ / inbox", "video_status"), ("🔍 Phân tích", "analyze")],
        [("📝 Xác minh nhãn", "review_next"), ("🧠 Học & đánh giá", "learn")]]),
    "knowledge": ("📊 Model & kết quả", [
        [("Model mô phỏng", "models"), ("Lịch sử đánh giá", "history")],
        [("Model video / báo cáo", "video_status")]]),
    "datahub": ("📚 Kho dữ liệu AI\nKiểm tra nguồn, audit và báo cáo thật. Không tự tải dữ liệu khi quyền sử dụng chưa được xác minh.", [
        [("📋 Nguồn đã nghiên cứu", "data_sources"), ("📊 Kết quả audit", "data_audit")],
        [("🧠 Kiến thức", "data_insights"), ("Hướng dẫn nhập", "data_help")], [("🎬 Video", "video")]]),
    "system": ("⚙️ Hệ thống", [
        [("📄 Nhật ký", "logs"), ("ℹ️ Phiên bản", "version")],
        [("⬆️ Cập nhật source", "update"), ("Tiến độ update", "update_status")]]),
}
_lock = Lock()
_pending = {}
_reviews = {}


def markup(rows):
    return {"inline_keyboard": [[{"text": label, "callback_data": PREFIX+action}
                                 for label, action in row] for row in rows]}


def page(name, text=None):
    header, buttons = PAGES[name]
    rows = buttons + ([] if name == "home" else [[("🏠 Menu chính", "home")]])
    return {"text": (header if text is None else text)[:3500], "reply_markup": markup(rows)}


def authorized(update):
    try:
        chat, user = int(os.environ["TFT_TELEGRAM_CHAT_ID"]), int(os.environ["TFT_TELEGRAM_USER_ID"])
        callback = update.get("callback_query")
        if callback is not None:
            message = callback["message"]
            data = callback.get("data", "")
            if not isinstance(data, str) or not data.startswith(PREFIX):
                return None
            sender = callback.get("from", {})
        else:
            message = update["message"]
            sender = message.get("from", {})
        if (message["chat"]["type"] != "private" or message["chat"]["id"] != chat
                or sender.get("id") != user):
            return None
        return chat, user, message, callback
    except (KeyError, ValueError, TypeError, AttributeError):
        return None


def _legacy(chat, user, command):
    return handle_from_env({"message": {"chat": {"id": chat, "type": "private"},
                                        "from": {"id": user}, "text": command}}) or "Không có phản hồi."


def _video_status():
    from research_lab.video.jobs import root_dir, status
    try:
        s = status(root_dir())
        j = s["job"]
        result = j.get("result", {})
        text = (f"Video: {s['videos']} · báo cáo: {s['reports']} · model: {s['models']}\n"
                f"Hiệu chỉnh: {'✓' if s['calibrated'] else 'Chưa'}\n"
                f"Tác vụ: {j.get('action', '—')} · {j['state']}")
        if "accuracy" in result:
            text += f"\nAccuracy nhãn: {result['accuracy']:.1%} (baseline {result['majority_baseline']:.1%})"
        if "samples" in result:
            text += f"\nĐọc đủ trường: {result['complete']}/{result['samples']} mẫu"
        if "error" in j:
            text += "\n" + str(j["error"])[:180]
        return text
    except (ValueError, OSError, KeyError, TypeError):
        return "Chưa cấu hình kho video riêng tư."


def _video_start(action):
    from research_lab.video.jobs import root_dir, start
    if os.environ.get("TFT_RESEARCH_ALLOW_VIDEO") != "1":
        return "Video job chưa được bật trên server."
    try:
        client = LocalApi(os.environ.get("TFT_REMOTE_URL", "http://127.0.0.1:8766"),
                          read_tokens(Path(os.environ["TFT_TELEGRAM_API_TOKEN_FILE"]))[0],
                          os.environ.get("TFT_REMOTE_CA_FILE"))
        training = client.call("status")["training"]["state"]
        if training in {"running", "pausing", "stopping"}:
            return "Tạm dừng hoặc đợi training mô phỏng kết thúc trước khi chạy video."
        return start(root_dir(), action)
    except (OSError, KeyError, ValueError):
        return "Không khởi chạy được video; kiểm tra backend, thư mục và calibration.json."


def _confirmation(chat, user, action):
    nonce = token_urlsafe(12)
    now = monotonic()
    with _lock:
        for key in list(_pending):
            if _pending[key][0] < now:
                del _pending[key]
        if len(_pending) >= 32:
            _pending.pop(next(iter(_pending)))
        _pending[nonce] = (now+120, chat, user, action)
    prompt, _, back = CONFIRMS[action]
    return {"text": prompt + "\nXác nhận trong 2 phút.", "reply_markup": markup(
        [[("✅ Xác nhận", "ok:"+nonce), ("Hủy", "cancel:"+nonce)], [("🏠 Menu chính", "home")]])}



def _review_offer(chat, user, after=None):
    import hashlib
    from research_lab.video.engine import LABELS, load_json, validate_report, values
    from research_lab.video.jobs import root_dir, prepare
    try:
        root = root_dir()
        prepare(root)
        reports = sorted(p for p in (root / "reports").glob("*.json") if not p.is_symlink())
        if len(reports) > 500:
            return page("video", "Kho report quá lớn; hãy lưu trữ report cũ.")
        for path in reports:
            if after and path.name < after[0]:
                continue
            data = validate_report(load_json(path))
            for i, row in enumerate(data["samples"][1:], 1):
                if row["confirmed"] or (after and (path.name, i) <= after):
                    continue
                before, current = values(data["samples"][i-1]), values(row)
                if before is None or current is None:
                    continue
                nonce = token_urlsafe(12)
                now = monotonic()
                with _lock:
                    for key in list(_reviews):
                        if _reviews[key][0] < now:
                            del _reviews[key]
                    if len(_reviews) >= 32:
                        _reviews.pop(next(iter(_reviews)))
                    _reviews[nonce] = (now+300, chat, user, path.name, i,
                                       hashlib.sha256(path.read_bytes()).hexdigest())
                t0, t1 = data["samples"][i-1]["timestamp_ms"]/1000, row["timestamp_ms"]/1000
                text = (f"📝 Xác minh đoạn {t0:.1f}–{t1:.1f}s\n"
                        f"Video: {str(data.get('source_name', data['video_sha256'][:12]))[:100]}\n"
                        f"HP {before['hp']} → {current['hp']} · Vàng {before['gold']} → {current['gold']}\n"
                        f"Cấp {before['level']} → {current['level']}\n"
                        "Xem lại video và chỉ chọn nếu thấy rõ một hành động. "
                        "Không chắc / OCR sai / nhiều hành động thì bỏ qua.\n"
                        "Nút hết hạn sau 5 phút.")
                titles = ["Giữ vàng", "Chi vàng", "Lên cấp", "Đổi vị trí", "Khác"]
                buttons = [(title, f"rv:{nonce}:{j}") for j, title in enumerate(titles)]
                return {"text": text, "reply_markup": markup([buttons[:2], buttons[2:4], buttons[4:],
                    [("Bỏ qua", f"rv:{nonce}:skip"), ("Quay lại", "video")]])}
        return page("video", "Không còn khoảng đọc đủ số liệu cần xác minh. Mở lại mục này để xem các đoạn đã bỏ qua.")
    except (OSError, ValueError, KeyError, TypeError):
        return page("video", "Không đọc được report; kiểm tra dữ liệu local.")


def _review_decide(chat, user, action):
    import fcntl
    import hashlib
    from research_lab.video.engine import LABELS, load_json, review, validate_report
    from research_lab.video.jobs import root_dir, prepare
    parts = action.split(":")
    if len(parts) != 3 or parts[2] not in {"0", "1", "2", "3", "4", "skip"}:
        return page("video", "Nút không hợp lệ.")
    with _lock:
        record = _reviews.get(parts[1])
        if record and record[1:3] == (chat, user):
            del _reviews[parts[1]]
        else:
            record = None
    if not record or record[0] < monotonic():
        return page("video", "Xác minh hết hạn hoặc đã dùng.")
    _, _, _, name, index, digest = record
    if parts[2] == "skip":
        return _review_offer(chat, user, after=(name, index))
    if os.environ.get("TFT_RESEARCH_ALLOW_VIDEO") != "1":
        return page("video", "Chưa bật quyền ghi nhãn video.")
    try:
        root = root_dir()
        prepare(root)
        with (root / "job.lock").open("a") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                return page("video", "Đợi video job kết thúc rồi xác minh lại.")
            path = root / "reports" / name
            if path.is_symlink() or hashlib.sha256(path.read_bytes()).hexdigest() != digest:
                return page("video", "Report đã thay đổi; mở lại để xác minh.")
            data = validate_report(load_json(path))
            review(path, data["samples"][index]["timestamp_ms"], LABELS[int(parts[2])])
        return _review_offer(chat, user, after=(name, index))
    except (OSError, ValueError, KeyError, TypeError, IndexError):
        return page("video", "Không lưu được nhãn; kiểm tra report local.")


def _select(chat, user, action):
    if action in PAGES:
        return page(action)
    if action in {"data_sources", "data_audit", "data_help", "data_insights"}:
        import json
        try:
            catalog=json.loads((Path(__file__).resolve().parents[1]/"datahub/source_catalog.json").read_text(encoding="utf-8"))
            riley,kaggle,video=catalog["sources"]
            if action=="data_sources":
                text="GitHub RIleyyu1/TFT: audit-only; chưa xác minh quyền training.\nKaggle: CC0 được công bố, dữ liệu lịch sử 2022; cần kiểm tra quyền gốc và file CSV.\nVideo: cần clip được phép sử dụng."
            elif action=="data_audit":
                v=riley["verified"]; k=kaggle["verified"]
                text=(f"GitHub: {v['match_rows']} trận, {v['participant_rows']} người chơi; {v['complete_lobbies']} lobby đủ, {v['incomplete_lobbies']} thiếu.\n"
                      f"Kaggle v{k['version']}: {k['file_count_display']} file, {k['size_display']}; metadata đã kiểm tra, chưa có CSV thực.\nVideo thật đã kiểm chứng quyền: {video['verified']['actual_gameplay_videos']}.")
            elif action=="data_insights":
                text="Không học lẫn patch/set. Lõi trống = chưa biết, không phải không chọn. Cấp cuối trận không chứng minh lên cấp gây thắng. Video cần xác minh nhãn; model outcome không phải policy. Xem DATA_HUB.md / knowledge_notes.json."
            else:
                text="Nhập CSV local qua SSH, kiểm tra nguồn và hash trước học. Xem research_lab/DATA_HUB.md. Video tiếp tục dùng menu Video Learning; không đồng bộ tự động khi chưa có quyền."
            return page("datahub",text)
        except (OSError,ValueError,KeyError):
            return page("datahub","Không đọc được danh mục nguồn.")

    if action in COMMANDS:
        command, back = COMMANDS[action]
        return page(back, _legacy(chat, user, command))
    if action in CONFIRMS:
        return _confirmation(chat, user, action)
    if action.startswith(("ok:", "cancel:")):
        nonce = action.split(":", 1)[1]
        with _lock:
            record = _pending.get(nonce)
            if record and record[1:3] == (chat, user):
                del _pending[nonce]
            else:
                record = None
        if not record or record[0] < monotonic():
            return page("home", "Xác nhận đã hết hạn hoặc đã dùng.")
        _, command, back = CONFIRMS[record[3]]
        if action.startswith("cancel:"):
            return page(back, "Đã hủy.")
        result = _video_start(command.split(":")[1]) if command.startswith("video:") else _legacy(chat, user, command)
        return page(back, result)
    if action == "video_status":
        return page("video", _video_status())
    if action == "review_next":
        return _review_offer(chat, user)
    if action.startswith("rv:"):
        return _review_decide(chat, user, action)
    return page("home", "Nút không còn hợp lệ.")


def dispatch(update, call_bot):
    auth = authorized(update)
    if auth is None:
        return False
    chat, user, message, callback = auth
    if callback is not None:
        # Clear spinner before making local API calls; edit the same message instead of spamming chat.
        call_bot("answerCallbackQuery", {"callback_query_id": callback["id"]})
        reply = _select(chat, user, callback["data"][len(PREFIX):])
        call_bot("editMessageText", {"chat_id": chat, "message_id": message["message_id"], **reply})
        return True
    text = message.get("text")
    if isinstance(text, str) and text.split("@", 1)[0].strip() in {"/research", "/research_help"}:
        reply = page("home")
    elif message.get("caption") == "/research_video" and isinstance(message.get("video"), dict):
        if os.environ.get("TFT_RESEARCH_ALLOW_VIDEO") != "1":
            reply = page("video", "Chưa bật nhận video trên server.")
        else:
            from research_lab.video.jobs import root_dir
            from research_lab.video.telegram_upload import accept_video
            try:
                result = accept_video(message["video"], root_dir(), os.environ["TFT_TELEGRAM_BOT_TOKEN_FILE"])
            except (OSError, ValueError, KeyError, TypeError):
                result = "Không lưu được video. Kiểm tra quota 20 MB/video, cấu hình và kết nối; video lớn dùng SCP."
            reply = page("video", result)
    else:
        return False
    call_bot("sendMessage", {"chat_id": chat, **reply})
    return True


def compact_commands(existing):
    """Return a command list for the same Telegram scope; preserve non-research entries.

    Does not register remotely. The existing bot owner can apply this explicitly.
    """
    preserved = [dict(item) for item in existing
                 if item.get("command") != "research" and not str(item.get("command", "")).startswith("research_")]
    if len(preserved) >= 100:
        raise ValueError("command list full; choose one command to remove first")
    return preserved + [{"command": "research", "description": "Menu TFT AI Research Lab"}]
