#!/usr/bin/env python3
"""Preflight commands for emulator-runner, which executes each script line separately.

The runner invokes /usr/bin/sh -c for each noncomment line. Validate each
line on its own, so multi-line "if ... then ... fi" blocks fail before boot.
No Android SDK, APK or repository mutation is required.
"""
from pathlib import Path
import subprocess
import sys

workflow = Path(".github/workflows/screenshots.yml").read_text()
lines = workflow.splitlines()
markers = [i for i, line in enumerate(lines) if line.strip() == "script: |"]
if len(markers) != 1:
    sys.exit(f"Expected one emulator script block, found {len(markers)}")
start = markers[0] + 1
checked = 0
for lineno in range(start, len(lines)):
    line = lines[lineno]
    if line.strip() and not line.startswith("            "):
        break
    command = line[12:].strip() if line.startswith("            ") else ""
    if not command or command.startswith("#"):
        continue
    if command.endswith("\\"):
        sys.exit(f"Emulator script line {lineno + 1} spans multiple commands")
    check = subprocess.run(
        ["sh", "-n", "-c", command], capture_output=True, text=True, check=False
    )
    if check.returncode:
        sys.exit(
            f"Invalid standalone emulator script line {lineno + 1}: "
            f"{command}\n{check.stderr.strip()}"
        )
    checked += 1
if checked != 1 or 'bash tools/run-m07-emulator-lane.sh "$SPC_EMULATOR_LANE"' not in lines[start].strip():
    sys.exit("Expected one explicit emulator lane dispatcher")
pre = [i for i,line in enumerate(lines) if line.strip() == "pre-emulator-launch-script: |"]
if len(pre) != 1:
    sys.exit("Expected one pre-launch setup block")
setup = []
for line in lines[pre[0]+1:]:
    if line.strip() and not line.startswith("            "):
        break
    if line.strip() and not line.strip().startswith("#"):
        setup.append(line.strip())
if len(setup) != 2 or not setup[0].startswith("df -h ") or not setup[1].startswith('python3 tools/configure-motion-avd.py "$SPC_EMULATOR_LANE" '):
    sys.exit("Unexpected pre-launch setup commands")
for command in setup:
    subprocess.run(["sh", "-n", "-c", command], check=True)
subprocess.run(["bash", "-n", "tools/run-m07-emulator-lane.sh"], check=True)
print(f"EMULATOR_SHELL_PREFLIGHT_PASS commands={checked} prelaunch={len(setup)}")
