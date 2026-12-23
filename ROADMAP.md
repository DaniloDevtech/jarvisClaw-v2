# Roadmap

## Next phases

- [ ] **Local inference speed** — improve llama.cpp throughput while preserving the model's hidden reasoning and decision quality. Explore model/quantisation/server tuning and faster inference paths.
- [ ] **UI: local models** — move the whole llama.cpp models block out of Settings into its own dedicated destination.
- [ ] **UI: agent telemetry** — show a tokens/s speed counter and the total time taken for each task in Agent mode chat.

## Later phases

- [ ] Phase 2.7 — whisper.cpp voice input
- [ ] Phase 2.8 — MCP server surface (`jarvis_observe`, `jarvis_run_task`, `jarvis_act`, `jarvis_decide`, `jarvis_stop`)
- [ ] Phase 2.9 — per-step telemetry (six clocks) as JSONL with a replay command
- [ ] Phase 2.12 — VoiceStudio natural TTS (Sherpa-ONNX) replacing Android TTS
- [ ] Optional cloud fallback for non-sensitive hard tasks, privacy-gated
- [ ] Cleanup: remove or fix the `gemma-4-e4b` catalog entry, further template grammar polish
- [ ] Optional media-generation cloud APIs
