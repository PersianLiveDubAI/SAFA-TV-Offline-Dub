# SAFA TV 0.8.32 – Audio and recognition tuning

- Increased live-player buffering reserve to reduce short network underruns. This can add startup delay and does not repair an unstable source stream.
- Enabled float PCM output where supported by Media3; the PCM tap already handles both float and 16-bit PCM.
- Increased the online dubbing PCM queues and AudioTrack output reserve to reduce dropped/underrun speech chunks.
- Upgraded offline multilingual recognition from quantized Whisper Tiny to quantized Whisper Base. The app downloads the official sherpa-onnx `sherpa-onnx-whisper-base.tar.bz2` archive and uses `base-encoder.int8.onnx`, `base-decoder.int8.onnx`, and `base-tokens.txt`.
- Increased offline capture/phrase queue headroom and adjusted speech segmentation and Persian TTS pacing.

Note: Whisper Base is more accurate than Tiny in many cases but uses more memory/CPU and may be slower on low-end devices. This source package was not built or device-tested in this environment.
