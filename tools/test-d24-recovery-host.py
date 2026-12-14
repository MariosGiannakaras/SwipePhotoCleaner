"""Exercise the actual D24 host script with disposable mock ADB, not Android."""
import concurrent.futures
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
HOST = ROOT / "tools/run-d24-repair-probe.sh"
START = [
    "FOREIGN_ANDROID_CONSENT approve=false result=0",
    "FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true",
    "FOREIGN_ANDROID_CONSENT approve=true result=-1",
    "FOREIGN_RECOVERY_STOP stage=REINDEX_RETURNED writes=1 terminal_refused=true",
    "FOREIGN_RECOVERY_START durable_return=true fixtures_retained=true",
]
FENCED = "FOREIGN_RECOVERY_REBOOT_FENCED device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false"

WITNESS = "FOREIGN_RECOVERY_REMOUNT_WITNESS selected_ctime=same selected_mtime=same selected_path_uuid=default selected_volume_uuid=unavailable selected_volume=same peer_ctime=changed peer_mtime=same peer_path_uuid=default peer_volume_uuid=unavailable peer_volume=same read_only=true"


def positive(grant, reboot):
    return ([WITNESS] if reboot else []) + [
        f"FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant={grant} peer_grant=absent",
        "FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true",
        "FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true",
        "FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=" + str(reboot).lower() + " external_samsung=NOT_RUN",
    ]


ADB = r'''#!/usr/bin/env bash
set -eu
printf '%s\n' "$*" >> "$MOCK_DIR/calls"
case "$*" in
  'shell getprop ro.build.version.sdk') echo 37 ;;
  'shell getprop ro.build.fingerprint') echo mock ;;
  'shell getprop sys.boot_completed') if [[ "$MOCK_FAULT" == boot-not-ready ]]; then echo 0; else echo 1; fi ;;
  'shell cat /proc/sys/kernel/random/boot_id') cat "$MOCK_DIR/boot" ;;
  'shell pm list packages '*|'install '*|'shell pm grant '*) ;;
  'shell am force-stop '*)
    [[ "$MOCK_FAULT" != force-stop ]] || exit 1
    if [[ "$MOCK_FAULT" == restart-boot-changed ]]; then echo bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb > "$MOCK_DIR/boot"; fi ;;
  'shell pidof '*)
    if [[ "$MOCK_FAULT" == still-running ]]; then echo 42; exit 0; fi
    [[ "$MOCK_FAULT" != pid-error ]] || exit 2
    exit 1 ;;
  reboot)
    [[ "$MOCK_FAULT" != reboot-error ]] || exit 1
    if [[ "$MOCK_FAULT" == bad-boot ]]; then echo invalid > "$MOCK_DIR/boot"
    elif [[ "$MOCK_FAULT" != same-boot ]]; then echo bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb > "$MOCK_DIR/boot"; fi ;;
  wait-for-device) ;;
  'shell am instrument '*)
    while (($#)); do
      case "$1" in class) shift; klass="${1%#*}"; method="${1#*#}";; spcRepairProbeOnly) shift; mode="$1";; esac
      shift
    done
    if [[ "$mode" == *-start ]]; then phase=start; else phase=resume; fi
    printf '%s\n' "$phase" > "$MOCK_DIR/phase"
    for code in 1 0; do
      printf 'INSTRUMENTATION_STATUS: class=%s\nINSTRUMENTATION_STATUS: test=%s\nINSTRUMENTATION_STATUS_CODE: %s\n' "$klass" "$method" "$code"
    done
    if [[ "$MOCK_FAULT" == "$phase-extra-status" ]]; then echo 'INSTRUMENTATION_STATUS_CODE: -2'; fi
    printf 'OK (1 test)\nINSTRUMENTATION_CODE: -1\n'
    [[ "$MOCK_FAULT" != "$phase-exit" ]] || exit 1 ;;
  'logcat -c') ;;
  'logcat -d '*)
    phase=$(cat "$MOCK_DIR/phase")
    while IFS= read -r line; do printf 'I/SPC_D24_FOREIGN( 123): %s\n' "$line"; done < "$MOCK_DIR/$phase" ;;
  *) exit 99 ;;
esac
exit 0
'''


def run(case):
    name, scope, start, resume, fault, ok, outcome, expected_resume = case
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        (d / "calls").touch()
        (d / "boot").write_text("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\n")
        for phase, lines in (("start", start), ("resume", resume)):
            (d / phase).write_text("\n".join(lines) + "\n" if lines else "")
        adb = d / "adb"
        adb.write_text(ADB)
        adb.chmod(0o755)
        # Shorten only the mock reboot wait; exercise the script's real timeout path.
        timeout = d / "timeout"
        timeout.write_text('#!/bin/bash\nif [[ "$3" == 240s ]]; then set -- "$1" "$2" 3s "${@:4}"; fi\nexec /usr/bin/timeout "$@"\n')
        timeout.chmod(0o755)
        env = dict(os.environ, PATH=f"{d}:{os.environ['PATH']}", MOCK_DIR=str(d), MOCK_FAULT=fault,
                   RUNNER_ENVIRONMENT="github-hosted", SPC_D24_SCOPE=scope)
        proc = subprocess.run(["bash", str(HOST)], cwd=d, env=env, capture_output=True, text=True, timeout=30)
        calls = [line.split() for line in (d / "calls").read_text().splitlines()]
        invocations = [a[a.index("spcRepairProbeOnly") + 1] for a in calls if a[:3] == ["shell", "am", "instrument"]]
        expected = ["foreign-reindex-recovery-start"]
        if expected_resume:
            expected.append("foreign-reindex-recovery-restart" if scope.endswith("-restart") else "foreign-reindex-recovery-resume")
        outcomes = [line for line in proc.stdout.splitlines() if line.startswith("D24_RECOVERY_OUTCOME ")]
        assert (proc.returncode == 0) == ok, (name, proc.returncode, proc.stdout, proc.stderr)
        assert invocations == expected, (name, invocations, expected)
        assert outcomes == ([outcome] if outcome else []), (name, outcomes, proc.stdout)
        assert sum(a == ["reboot"] for a in calls) <= 1, (name, calls)
        assert sum(a[:3] == ["shell", "am", "force-stop"] for a in calls) <= 1, (name, calls)
        if not expected_resume and fault.startswith("start-"):
            assert not any(a == ["reboot"] or a[:3] == ["shell", "am", "force-stop"] for a in calls), (name, calls)
    return name


def main():
    restart = "reindex-recovery-restart"
    reboot = "reindex-recovery"
    cases = []
    for scope, grant, boot in ((restart, "absent", False), (restart, "present", False), (reboot, "absent", True)):
        result = f"D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=true selected_grant={grant} reboot={str(boot).lower()}"
        cases.append((f"{scope}-{grant}", scope, START, positive(grant, boot), "", True, result, True))
    cases.append(("reboot-fenced", reboot, START, [WITNESS, FENCED], "", True,
                  "D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=false", True))
    for scope, boot in ((restart, False), (reboot, True)):
        resume = positive("absent", boot)
        cases.append((f"{scope}-legacy-recheck-marker", scope, START,
                      [line.replace(" explicit_recheck=true stale_guard_refused=true prepared_no_write=true", "") for line in resume], "", False, None, True))
        for phase, lines in (("start", START), ("resume", resume)):
            for i in range(len(lines)):
                for kind, modified in (("missing", lines[:i]+lines[i+1:]),
                                       ("duplicate", lines[:i]+[lines[i]]+lines[i:]),
                                       ("wrong", lines[:i]+[lines[i]+" wrong=true"]+lines[i+1:])):
                    cases.append((f"{scope}-{phase}-{kind}-{i}", scope,
                                  modified if phase == "start" else START,
                                  modified if phase == "resume" else resume,
                                  "", False, None, phase == "resume"))
            cases.append((f"{scope}-{phase}-order", scope, list(reversed(START)) if phase == "start" else START,
                          list(reversed(resume)) if phase == "resume" else resume, "", False, None, phase == "resume"))
            for fault in (phase+"-extra-status", phase+"-exit"):
                cases.append((f"{scope}-{fault}", scope, START, resume, fault, False, None, phase == "resume"))
    for fault in ("force-stop", "still-running", "pid-error", "restart-boot-changed"):
        cases.append((fault, restart, START, positive("absent", False), fault, False, None, False))
    for fault in ("reboot-error", "same-boot", "bad-boot", "boot-not-ready"):
        cases.append((fault, reboot, START, [WITNESS, FENCED], fault, False, None, False))
    for name, scope, resume in (("fence-wrong-mode", restart, [FENCED]),
                                ("fence-plus-positive", reboot, [WITNESS, FENCED]+positive("absent", True)),
                                ("fence-duplicate", reboot, [WITNESS, FENCED, FENCED]),
                                ("fence-missing-witness", reboot, [FENCED]),
                                ("fence-invalid-witness", reboot, [WITNESS.replace("selected_ctime=same", "selected_ctime=unknown"), FENCED]),
                                ("fence-duplicate-witness", reboot, [WITNESS, WITNESS, FENCED]),
                                ("fence-wrong-witness-order", reboot, [FENCED, WITNESS]),
                                ("reboot-grant-present", reboot, positive("present", True)),
                                ("restart-reboot-marker", restart, positive("absent", True))):
        cases.append((name, scope, START, resume, "", False, None, True))
    if len(sys.argv) > 1:
        part, parts = map(int, sys.argv[1].split("/"))
        assert 0 <= part < parts
        cases = cases[part::parts]
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        results = list(pool.map(run, cases))
    assert len(set(results)) == len(cases)
    positives = sum(case[5] for case in cases)
    print(f"D24_RECOVERY_HOST_CASES passed={len(results)} positive={positives} negative={len(results)-positives}")


if __name__ == "__main__":
    main()
