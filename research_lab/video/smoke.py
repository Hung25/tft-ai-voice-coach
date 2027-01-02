"""Optional Cloud integration test: original numeric synthetic clips, no game assets.

Requires Pillow + FFmpeg + Tesseract with English and a TrueType font.
The synthetic labels are defined by the fixture, not inferred from ambiguous OCR.
"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from time import perf_counter

from .engine import analyze, review, values
from .learner import train, predict

CLIPS = [
    [(90,50,4),(82,40,4),(70,30,5),(68,30,5)],
    [(99,55,4),(88,45,4),(77,35,5),(66,35,5)],
    [(96,52,4),(89,42,4),(76,32,5),(63,32,5)],
]
LABELS = ("spend", "level_up", "hold")


def run(font_path):
    from PIL import Image, ImageDraw, ImageFont
    font = ImageFont.truetype(str(font_path), 56)
    calibration = Path(__file__).with_name("calibration.example.json")
    start = perf_counter()
    with TemporaryDirectory() as tmp:
        root = Path(tmp)
        paths, counts = [], {"correct": 0, "wrong": 0, "missing": 0}
        for i, samples in enumerate(CLIPS):
            for t, expected in enumerate(samples):
                image = Image.new("RGB", (640,240), "white")
                draw = ImageDraw.Draw(image)
                for x, value in zip((20,232,445), expected):
                    draw.text((x,12), str(value), font=font, fill="black")
                image.save(root / f"frame{t}.png")
            video = root / f"clip{i}.mp4"
            subprocess.run([shutil.which("ffmpeg") or "ffmpeg", "-v", "error", "-y", "-framerate", "1",
                "-i", str(root/"frame%d.png"), "-c:v", "libx264", "-pix_fmt", "yuv420p", str(video)],
                check=True, timeout=30)
            path = root / f"report{i}.json"
            report = analyze(video, calibration, path, interval=1, max_samples=4)
            for sample, expected in zip(report["samples"], samples):
                for key, truth in zip(("hp","gold","level"), expected):
                    read = sample["fields"][key]
                    key = "missing" if read is None else "correct" if read["value"] == truth else "wrong"
                    counts[key] += 1
            # Ground truth comparisons stand in for human review of these generated clips.
            for j, label in enumerate(LABELS, 1):
                if all(values(report["samples"][k]) == dict(zip(("hp","gold","level"), samples[k]))
                       for k in (j-1,j)):
                    review(path, j*1000, label)
            paths.append(path)
        model = train(paths, root/"model.json", patch="research-demo")
        result = {"fixture": "3 generated 4-second numeric HUD clips (not TFT footage)",
                  "fields": counts, "total_fields": sum(counts.values()), "elapsed_s": round(perf_counter()-start, 3),
                  "training_videos": len(model["train_videos"]), "held_out_videos": len(model["test_videos"]),
                  "evaluation": model["evaluation"],
                  "prediction": predict(model, {"hp":82,"gold":40,"level":4})}
        assert counts["correct"] >= 30 and counts["wrong"] == 0, result
        return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--font", type=Path, default=Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"))
    args = parser.parse_args()
    print(json.dumps(run(args.font), ensure_ascii=False, indent=2))
