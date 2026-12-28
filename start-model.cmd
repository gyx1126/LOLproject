@echo off
setlocal
cd /d "%~dp0.local-tools\vision-eval" || exit /b 1
runtime\llama-server.exe --model Qwen3VL-2B-Instruct-Q4_K_M.gguf --mmproj mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf --alias local-vision --host 127.0.0.1 --port 18081 --ctx-size 4096 --threads 8 --n-gpu-layers 0 --no-mmproj-offload --parallel 1 --offline
