# Replay fixture licenses

Every fixture under `fixtures/` is synthetic PCM generated for this test
harness. No fixture is a recording of a person, a room, or a device, and no
third-party sample library was used.

- Generator: a short Python script (kept out of the repo, parameters below)
  writing 16-bit PCM WAV at 16 kHz mono, plus one hand-written epoch CSV.
- Sounds are pure sine bursts (snore-like 150 Hz pulses, 1 kHz talk-like tone,
  300 Hz cough-like burst, decaying 120 Hz bump thud), seeded filtered noise
  for the fan fixture (Python `random` with seed 20261226, 9-tap moving
  average), and silence. Deterministic: re-running the generator with the
  same parameters reproduces the same bytes.
- License: the project license applies (see repository `LICENSE`). The
  fixtures are effectively CC0/public-domain-equivalent project assets; treat
  them as part of the codebase.

Golden expectations live in `../golden.json`. They are characterization
locks on current production behaviour, not clinical ground truth: for
example the fan and bump fixtures record what the classifier emits today.
The `acceptance` split (`quiet.wav`, `cough.wav`) is frozen - never edit
those fixtures or their expectations to make a tuning change pass; change
the tuning fixtures instead and let the acceptance set judge the result.
