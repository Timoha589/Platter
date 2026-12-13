"""Blind, level-matched AutoMix comparisons from two autoMixSnapshot exports. No audio device."""
import argparse
import csv
import json
import random
import re
import subprocess
from pathlib import Path

import numpy as np
from scipy import signal
from scipy.io import wavfile

HERE = Path(__file__).resolve().parent
PAD_MS = 3000
CENTERS = np.array([60, 170, 310, 600, 1000, 3000, 6000, 12000, 14000, 16000])
SPLITS = np.sqrt(CENTERS[:-1] * CENTERS[1:])


def clock(curve):
    """Wall time on a common sample clock. Kotlin's progress is outgoing media time."""
    return np.r_[0., np.cumsum(np.diff(curve[:, 0]) * 2 / (curve[1:, 1] + curve[:-1, 1]))]


def ffmpeg(audio, hz, *options):
    return subprocess.run([
        "ffmpeg", "-nostdin", "-hide_banner", "-nostats", "-f", "f32le", "-ar", str(hz),
        "-ac", str(audio.shape[1]), "-i", "-", *options, "-"
    ], input=audio.astype("<f4").tobytes(), capture_output=True, check=True)


def deck(path, track, start, wall, rates):
    hz, samples = wavfile.read(path, mmap=True)
    if samples.dtype != np.int16 or hz < 32000 or abs(len(samples) / hz - track["duration"]) > .1:
        raise ValueError(f"{path}: expected matching PCM16 recording at 32 kHz or higher")
    # Commands are scheduled in input media time. Keep ramp, mix and solo in one stretch.
    media = np.r_[0., np.cumsum(np.diff(wall) * (rates[1:] + rates[:-1]) / 2)]
    first = round(start * hz / 1000)
    last = first + round(media[-1] * hz / 1000)
    if first < 0 or last > len(samples) + hz // 10:
        raise ValueError(f"{path}: excerpt outside recording")
    audio = samples[first:last].reshape(-1, 1 if samples.ndim == 1 else samples.shape[1]) / 32768.
    count = round(wall[-1] * hz / 1000)
    if np.any(np.abs(rates - 1) > 1e-6):
        cmd = ";".join(f"{t/1000:.6f} rubberband tempo {r:.8f}" for t, r in zip(media[1:], rates[1:]))
        filt = f"asendcmd=c='{cmd}',rubberband=tempo={rates[0]:.8f}:channels=together"
        raw = ffmpeg(audio, hz, "-loglevel", "error", "-af", filt, "-f", "f32le").stdout
        audio = np.frombuffer(raw, dtype="<f4").reshape(-1, audio.shape[1])
    if abs(len(audio) - count) > hz * .15:
        raise ValueError(f"{path}: unexpected time-stretch duration")
    return hz, np.pad(audio[:count], ((0, max(0, count - len(audio))), (0, 0)))


def apply_curve(audio, hz, grid, gain, bands):
    # Approximate the ten EQ bands by complementary zero-phase crossovers.
    t = np.arange(len(audio)) * (1000 / hz)
    result = np.zeros_like(audio)
    previous = 0.
    for i, cut in enumerate([*SPLITS, None]):
        if cut is not None and np.array_equal(bands[:, i], bands[:, i + 1]):
            continue
        low = audio if cut is None else signal.sosfiltfilt(signal.butter(2, cut, fs=hz, output="sos"), audio, axis=0)
        result += (low - previous) * np.interp(t, grid, 10 ** (bands[:, i] / 20))[:, None]
        previous = low
    return result * np.interp(t, grid, gain)[:, None]


def render(row, directory, pre_ms=PAD_MS, post_ms=PAD_MS):
    curve = np.array(row["curve"])
    grid = clock(curve)
    window = row["window"]
    lead, recovery = np.array(row["lead"]), np.array(row["recovery"])
    pre = np.arange(1 - len(lead), 1) * 20
    post = np.arange(len(recovery)) * 20
    before = np.r_[-pre_ms, pre]
    lead = np.r_[1., lead]
    consumed = np.sum(np.diff(before) * (lead[:-1] + lead[1:]) / 2)
    suffix = ".wav" if row["split"] == "fixture" else "_44k.wav"
    a, b = row["from"], row["to"]
    hz, left = deck(directory / (a["id"] + suffix), a, window["startMs"] - consumed,
                    np.r_[before[:-1], grid] + pre_ms, np.r_[lead[:-1], curve[:, 1]])
    other, right = deck(directory / (b["id"] + suffix), b, window["cueMs"],
                        np.r_[grid[:-1], grid[-1] + post, grid[-1] + post_ms], np.r_[curve[:-1, 2], recovery, 1.])
    if hz != other or left.shape[1] != right.shape[1]:
        raise ValueError("Both inputs must have the same channel count and sample rate")
    offset = round(pre_ms * hz / 1000)
    n = len(left) - offset
    result = np.concatenate((left, right[n:]))
    result[offset:offset+n] = (
        apply_curve(left[offset:], hz, grid, curve[:, 3], curve[:, 5:15]) +
        apply_curve(right[:n], hz, grid, curve[:, 4], curve[:, 15:25]))
    fade = np.linspace(0, 1, hz // 40)[:, None]
    result[:len(fade)] *= fade
    result[-len(fade):] *= fade[::-1]
    return result, hz


def common_context(a, b):
    """Keep solo references on the same musical material when a native fade moves."""
    first, second = a["window"], b["window"]
    if a.get("mix") or b.get("mix"):
        if (first != second or a.get("lead") != b.get("lead") or a.get("recovery") != b.get("recovery")
                or [x[:3] for x in a["curve"]] != [x[:3] for x in b["curve"]]):
            raise ValueError("Fixed context requires matching beat windows and tempo ramps")
        return [(PAD_MS, PAD_MS)] * 2
    start = min(first["startMs"], second["startMs"])
    end = max(w["cueMs"] + w["fadeMs"] for w in (first, second))
    return [(PAD_MS + w["startMs"] - start, PAD_MS + end - w["cueMs"] - w["fadeMs"])
            for w in (first, second)]


def measure(audio, hz):
    report = ffmpeg(audio, hz, "-af", "ebur128=peak=true:framelog=verbose", "-f", "null").stderr.decode(errors="replace")
    summary = report.rsplit("Summary:", 1)[-1]
    lufs = float(re.search(r"I:\s+([-\d.]+)\s+LUFS", summary)[1])
    peak = float(re.search(r"Peak:\s+([-\d.]+)\s+dBFS", summary)[1])
    if lufs <= -70:
        raise ValueError("No measurable loudness")
    # Measure 400 ms windows every 100 ms, including both boundaries of the overlap.
    block = hz // 10
    def levels(samples):
        power = (samples[:len(samples)//block*block].astype(float)**2).reshape(-1, block, samples.shape[1]).mean(axis=(1, 2))
        # Bound silence so tiny fluctuations in the noise floor do not dominate the jump.
        return 10 * np.log10(np.maximum(np.convolve(power, np.ones(4)/4, "valid"), 1e-6))

    rms = levels(audio)
    bass = levels(signal.sosfiltfilt(signal.butter(3, [40, 110], "bandpass", fs=hz, output="sos"), audio, axis=0))
    def dip(db):
        quieter_side = min(np.median(db[8:22]), np.median(db[-22:-8]))
        return round(float(max(0., quieter_side - np.min(db[28:-28]))), 2)
    return dict(lufs=lufs, true_peak_db=peak, rms_dip_db=dip(rms), bass_dip_db=dip(bass),
                jump_db=round(float(np.max(np.abs(np.diff(rms[27:-27])))), 2))


def grid_error(row, grids):
    """Predicted beat offsets in outgoing media time, independent of the offline stretch."""
    plan = row.get("mix")
    if not plan or plan.get("bars") is not None or row["split"] == "fixture":
        return {}
    a = grids[row["from"]["id"]]["outro"]
    b = grids[row["to"]["id"]]["intro"]
    start = plan["outgoingBeatMs"]
    cue = plan["incomingBeatMs"]
    end = row["window"]["startMs"] + row["window"]["fadeMs"]
    times = [t for t in a[a.index(start):] if t <= end]
    paired = b[b.index(cue):][:len(times)]
    if not times or len(times) != len(paired):
        raise ValueError("Missing paired beats in the bundled grid")
    errors = np.abs((np.array(paired) - cue) / plan["tempoRatio"] - (np.array(times) - start))
    return dict(paired_beats=len(times), grid_max_ms=round(float(errors.max()), 2),
                grid_p95_ms=round(float(np.percentile(errors, 95)), 2))


def save_clip(path, clip, hz, measured, target):
    gain = 10 ** ((target - measured["lufs"]) / 20)
    if np.max(np.abs(clip)) * gain >= 1:
        raise ValueError("Normalization would clip")
    wavfile.write(path, hz, np.rint(clip * (32767 * gain)).astype("<i2"))


def compare(before, after, out, split, fixture=None, seed=None, fixed_context=False):
    def index(path):
        rows = [r for r in json.loads(path.read_text(encoding="utf-8")) if r["split"] == split]
        pairs = {(r["from"]["id"], r["to"]["id"]): r for r in rows}
        if not pairs or len(pairs) != len(rows):
            raise ValueError("Missing or repeated pair")
        return pairs
    baseline, candidate = index(before), index(after)
    if baseline.keys() != candidate.keys():
        raise ValueError("Snapshots have different pairs")
    directory = fixture if split == "fixture" else HERE.parent / "beat_trial" / "wav"
    if directory is None:
        raise ValueError("Supply the fixture directory")
    catalog = HERE.parents[1] / "automix-common/src/main/resources/automix-trial.json"
    grids = {t["id"]: t for t in json.loads(catalog.read_text(encoding="utf-8"))}
    out.mkdir(parents=True, exist_ok=False)
    listen = out / "listen"
    listen.mkdir()
    randomizer = random.Random(seed)
    keys = list(baseline)
    randomizer.shuffle(keys)
    answers, metrics = [], []
    for key in keys:
        a, b = baseline[key], candidate[key]
        if a["from"] != b["from"] or a["to"] != b["to"]:
            raise ValueError(f"Different recordings for {key}")
        changed = any(a[k] != b[k] for k in ("window", "curve", "lead", "recovery"))
        item = {"pair": key, "changed": changed}
        pads = common_context(a, b) if fixed_context else [(), ()]
        audio, hz = render(a, directory, *pads[0])
        item["before"] = {**measure(audio, hz), **grid_error(a, grids)}
        if changed:
            other, _ = render(b, directory, *pads[1])
            item["after"] = {**measure(other, hz), **grid_error(b, grids)}
            target = min(-18., *(m["lufs"] - m["true_peak_db"] - 1 for m in (item["before"], item["after"])))
            pair = f"{len(answers)+1:02d}"
            order = [("before", audio), ("after", other)]
            randomizer.shuffle(order)
            item.update(number=pair, A=order[0][0], B=order[1][0], target_lufs=round(target, 1))
            for label, (version, clip) in zip("AB", order):
                save_clip(listen / f"{pair}-{label}.wav", clip, hz, item[version], target)
            answers.append([pair, a["from"]["title"], a["to"]["title"]] + [""] * 7)
        else:
            item["after"] = item["before"]
            if split == "fixture":
                m = item["before"]
                target = min(-18., m["lufs"] - m["true_peak_db"] - 1)
                name = f"reference-{len(metrics)+1:02d}.wav" if len(keys) > 1 else "reference.wav"
                item["reference"] = name
                save_clip(listen / name, audio, hz, m, target)
        metrics.append(item)
    with (listen / "ratings.csv").open("w", newline="", encoding="utf-8-sig") as file:
        writer = csv.writer(file, delimiter=";")
        writer.writerow(["№", "Из", "В", "Обрезаны слова", "Двойные удары", "Провал баса", "Скачок уровня",
                         "Неестественный темп", "Предпочтение (A/B/=)", "Заметки"])
        writer.writerows(answers)
    (out / "metrics.json").write_text(json.dumps(metrics, indent=2, allow_nan=False), encoding="utf-8")
    print(f"{split}: {len(keys)} pairs, {len(answers)} distinct comparisons")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--split", choices=["tune", "holdout", "fixture"], default="tune")
    parser.add_argument("--fixture", type=Path)
    parser.add_argument("--seed", type=int)
    parser.add_argument("--fixed-context", action="store_true", help="Match solo references for native fades")
    compare(**vars(parser.parse_args()))
