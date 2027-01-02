#!/usr/bin/env bash
# Optional local video tooling; never modifies the existing API environment.
set -euo pipefail
umask 077
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VIDEO_DIR="${TFT_RESEARCH_VIDEO_DIR:-$HOME/.local/share/tft-research-video}"
if [[ -n "${TERMUX_VERSION:-}" ]] || [[ "${PREFIX:-}" == *com.termux* ]]; then
  pkg install -y ffmpeg tesseract
else
  if [[ "$(id -u)" == 0 ]]; then
    apt-get update
    apt-get install -y ffmpeg tesseract-ocr tesseract-ocr-eng
  else
    sudo apt-get update
    sudo apt-get install -y ffmpeg tesseract-ocr tesseract-ocr-eng
  fi
fi
mkdir -p "$VIDEO_DIR"
chmod 700 "$VIDEO_DIR"
cd "$ROOT"
python3 -c 'from research_lab.video.jobs import prepare, root_dir; prepare(root_dir())'
command -v ffmpeg
command -v tesseract
tesseract --list-langs 2>/dev/null | grep -qx eng || { echo 'English OCR data missing; install eng.traineddata via trusted distro packages.' >&2; exit 1; }
echo "Video tools ready. Create $VIDEO_DIR/calibration.json for your actual recording layout before analyzing. Example only: research_lab/video/calibration.example.json"
