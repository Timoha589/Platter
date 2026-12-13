import csv
import tempfile
import unittest
from pathlib import Path

import numpy as np
from scipy.io import wavfile

import compare


class ComparisonTest(unittest.TestCase):
    def test_native_fades_use_the_same_solo_sections_despite_a_changed_cue_and_length(self):
        a = dict(window=dict(startMs=20000, cueMs=0, fadeMs=5000))
        b = dict(window=dict(startMs=19500, cueMs=300, fadeMs=2500))
        self.assertEqual(compare.common_context(a, b), [(3500, 3000), (3000, 5200)])
        with self.assertRaises(ValueError):
            compare.common_context(dict(a, mix={"tempoRatio": .95}), b)

    def test_splits_are_fixed_and_do_not_leak_reversed_pairs(self):
        with (compare.HERE / "pairs.csv").open(encoding="utf-8") as file:
            rows = list(csv.DictReader(file))
        self.assertEqual(len(rows), 50)
        self.assertEqual(len({(r["from"], r["to"]) for r in rows}), 50)
        self.assertTrue(all(r["from"] != r["to"] for r in rows))
        tune, holdout = ([(r["from"], r["to"]) for r in rows if r["split"] == split]
                         for split in ("tune", "holdout"))
        self.assertEqual((len(tune), len(holdout)), (30, 20))
        self.assertFalse(set(tune).intersection((b, a) for a, b in holdout))

    def test_common_clock_keeps_the_ratio_during_a_ramp(self):
        curve = np.array([[0, .9, .945], [20, 1., 1.05], [35, 1.03, 1.0815]])
        grid = compare.clock(curve)
        for column, ratio in [(1, 1.), (2, 1.05)]:
            consumed = np.diff(grid) * (curve[:-1, column] + curve[1:, column]) / 2
            np.testing.assert_allclose(consumed, np.diff(curve[:, 0]) * ratio)

    def test_grid_metric_ignores_beats_after_the_fade(self):
        grids = {"a": {"outro": [100, 600, 1100, 1600]}, "b": {"intro": [0, 550, 1089, 2000]}}
        row = dict(split="tune", mix=dict(outgoingBeatMs=100, incomingBeatMs=0, tempoRatio=1.1),
                   window=dict(startMs=0, fadeMs=1200), to=dict(id="b"))
        row["from"] = dict(id="a")
        result = compare.grid_error(row, grids)
        self.assertEqual(result["paired_beats"], 3)
        self.assertEqual(result["grid_max_ms"], 10)

    def test_linear_gain_preserves_stereo_and_rejects_clipping(self):
        samples = np.array([[.25, -.5], [.5, 0.]])
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "clip.wav"
            compare.save_clip(path, samples, 44100, {"lufs": -18}, -18)
            hz, saved = wavfile.read(path)
            self.assertEqual(hz, 44100)
            np.testing.assert_allclose(saved / 32767, samples, atol=1/32767)
            with self.assertRaises(ValueError):
                compare.save_clip(path, samples, hz, {"lufs": -30}, -18)


if __name__ == "__main__":
    unittest.main()
