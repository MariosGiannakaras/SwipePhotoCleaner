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
subprocess.run(["bash", "-n", "tools/run-audit-residual.sh"], check=True)
# The emulator action splits both command blocks into standalone sh commands.
# The same guard must actually run in the isolated audit lane before boot.
residual = [i for i, line in enumerate(lines) if line == "      - name: Validate isolated residual harness"]
if len(residual) != 1 or lines[residual[0] + 1] != "        if: github.ref == 'refs/heads/ci-audit-residual'" or "          python3 tools/check-emulator-shell.py" not in lines[residual[0] + 2:residual[0] + 7]:
    sys.exit("Residual lane must run standalone shell preflight")
if 'audit-accessibility|audit-timeout|audit-performance) exec bash tools/run-audit-residual.sh "$lane" ;;' not in Path("tools/run-m07-emulator-lane.sh").read_text():
    sys.exit("Missing isolated audit lane dispatch")
# A failed JVM-only download must not suppress the independent native lane.
# No continue-on-error and no relaxed test/summary gates.
def unique_step(name):
    marker = "      - name: " + name
    matches = [i for i, line in enumerate(lines) if line == marker]
    if len(matches) != 1:
        sys.exit(f"Expected one workflow step {name}, found {len(matches)}")
    return matches[0]

native = unique_step("Run on actual Android 37 MediaStore in disposable emulator")
unit = unique_step("Provision exact unit-test runtime (bounded pinned artifact download retry)")
compile_lint = unique_step("Compile app, unit and instrumented Kotlin and lint (no APK)")
jvm = unique_step("Run JVM unit tests (no APK)")
if not native < unit < compile_lint < jvm:
    sys.exit("JVM-only prerequisites must follow native execution, with full checks retained")
for step, prior in (
    (unit, "android_runtime"),
    (compile_lint, "unit_runtime"),
    (unique_step("Verify final merged release manifest (no APK)"), "compile_lint"),
    (unique_step("Check compiled AndroidJUnit4 test method signatures"), "release_manifest"),
    (unique_step("Provision pinned Robolectric SDK (bounded transient download retry)"), "compiled_signatures"),
    (jvm, "robolectric_sdk"),
):
    condition = "        if: ${{ !cancelled() && matrix.lane == 'connected' && steps." + prior + ".outcome == 'success' }}"
    if lines[step + 2] != condition:
        sys.exit(f"Unexpected independent validation condition at line {step + 1}")
print(f"EMULATOR_SHELL_PREFLIGHT_PASS commands={checked} prelaunch={len(setup)}")
