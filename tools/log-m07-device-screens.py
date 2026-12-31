#!/usr/bin/env python3
"""Read synthetic screenshot evidence from Android UiAutomator test-run shell storage.

The instrumented runner uninstalls its target package after test completion;
these screenshots are taken with shell identity in non-MediaStore /data/local/tmp,
never personal media or public gallery. Bounded CI logs replace artifacts.
"""
import base64
import subprocess
import argparse
import os
from connected_test_plan import SCREEN_LANES, screen_shard

parser = argparse.ArgumentParser()
parser.add_argument("--allow-missing", action="store_true")
selection = parser.add_mutually_exclusive_group()
selection.add_argument("--only", nargs="+", metavar="SCREEN_ID")
selection.add_argument("--shard", choices=SCREEN_LANES)
args = parser.parse_args()
ALLOW_MISSING = args.allow_missing
COMPACT = os.environ.get("SPC_COMPACT_VISUAL") == "1"
if COMPACT:
    from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES

DIRECTORY = "/data/local/tmp/SwipePhotoCleanerM07"
SCREEN_IDS = (
    "review-batch-progress",
    "review-other-batch-progress",
    "review-move-stopping",
    "review-move-stopped",
    "pair-remove-confirmation",
    "pair-remove-orphan-home",
    "appearance-settings-light",
    "appearance-home-light",
    "appearance-settings-dark",
    "appearance-home-dark",
    "appearance-editor-light",
    "appearance-folder-picker-light",
    "appearance-move-review-light",
    "appearance-preview-light",
    "appearance-info-light",
    "appearance-trash-review-light",
    "appearance-sort-light",
    "appearance-sort-date-menu-light",
    "appearance-sort-media-menu-light",
    "appearance-sort-options-light",
    "appearance-sort-order-menu-light",
    "appearance-sort-browse-light",
    "appearance-source-albums-light",
    "appearance-similarity-light",
    "appearance-ab-picker-light",
    "appearance-ab-comparison-light",
    "appearance-editor-dark",
    "appearance-folder-picker-dark",
    "appearance-move-review-dark",
    "appearance-preview-dark",
    "appearance-info-dark",
    "appearance-trash-review-dark",
    "appearance-sort-dark",
    "appearance-sort-date-menu-dark",
    "appearance-sort-media-menu-dark",
    "appearance-sort-options-dark",
    "appearance-sort-order-menu-dark",
    "appearance-sort-browse-dark",
    "appearance-source-albums-dark",
    "appearance-similarity-dark",
    "appearance-ab-picker-dark",
    "appearance-ab-comparison-dark",
    "home-populated",
    "home-entrance-early",
    "home-entrance-mid",
    "home-storage-expanded",
    "home-entrance-settled",
    "home-entrance-reduced",
    "home-entrance-reduced-settled",
    "home-single",
    "editor-single",
    "home-storage",
    "similarity-results",
    "sort-burst-card",
    "sort-group-unavailable",
    "similarity-burst-results",
    "comparison-tools-exact",
    "comparison-tools-burst",
    "comparison-progress-held",
    "comparison-group-actions",
    "similarity-duplicate-folders",
    "similarity-duplicate-choice",
    "similarity-duplicate-files",
    "similarity-duplicate-priority",
    "date-repair-scope-light",
    "date-repair-correction-light",
    "date-repair-sources-light",
    "date-repair-review-light",
    "date-repair-correction-dark",
    "date-repair-empty-light",
    "date-repair-incomplete-reasons",
    "date-repair-empty-large-light",
    "date-repair-correction-large-light",
    "date-repair-correction-large-dark",
    "date-repair-empty-large-dark",
    "gallery-duplicates-results", "gallery-duplicates-rescan-menu", "gallery-duplicates-source-albums",
    "similarity-compare-a",
    "similarity-compare-b",
    "similarity-compare-multiple",
    "similarity-compare-from-results",
    "gallery-compare-selection",
    "gallery-compare-b",
    "gallery-compare-correction",
    "gallery-compare-excluded",
    "gallery-compare-split",
    "similarity-difference-overlay-a",
    "similarity-difference-overlay-split",
    "similarity-difference-registered",
    "configuration-backup",
    "settings-all-files-access",
    "configuration-import-review",
    "home-reordered-pairs",
    "sort-photo",
    "sort-undo",
    "sort-source-albums",
    "sort-position-options",
    "sort-browse-album",
    "sort-live-new-card",
    "sort-time-filter",
    "date-month-picker",
    "date-range-picker",
    "sort-video-filter",
    "sort-classified-empty",
    "sort-deferred-empty",
    "sort-video-preview",
    "sort-video-completed",
    "sort-all-media-filter",
    "sort-info",
    "sort-drag-right",
    "sort-drag-left",
    "sort-return-right",
    "sort-return-left",
    "review-populated",
    "preview",
    "review-selected",
    "move-confirmation",
    "review-confirmation-blocked",
    "home-long-name",
    "review-long-name",
    "review-error-details",
    "settings-exclusions",
    "settings-exclusion-tree",
    "exclusion-picker-tree",
    "folder-picker-settings",
    "folder-picker-editor",
    "review-destination-groups",
    "review-destination-filtered",
    "operation-history-list",
    "operation-history-expanded",
    "review-multi",
    "review-multi-selected",
    "review-filter-editor",
    "review-drag-selected",
    "review-partial-result",
    "review-partial-retry",
    "review-compact-selected",
    "review-compact-confirmation",
    "review-expanded-selected",
    "sort-svg-preview",
    "release-before",
    "release-right-next-early",
    "release-right-next-mid",
    "release-next-rest",
    "release-left-final-early",
    "release-left-final-mid",
    "release-final-empty",
    "release-right-final-early",
    "release-right-final-mid",
    "system-write-cancel",
    "system-write-approve",
    "background-operation-progress",
    "background-operation-result",
    "background-trash-progress",
    "background-trash-result",
    "system-trash-cancel",
    "system-trash-approve",
    "trash-review",
    "trash-selected",
    "trash-confirmation",
    "trash-return-selected",
    "preview-zoom",
    "preview-return",
    "sort-vertical-held-up",
    "sort-vertical-held-down",
    "sort-vertical-next",
    "sort-vertical-previous",
    "sort-diagonal-next",
    "keep-held",
    "trash-held",
    "keep-settled",
    "trash-settled",
    "editor-populated-long",
    "editor-duplicate-disabled",
    "editor-excluded-source",
    "review-scrolled-before",
    "review-scrolled-return",
    "preview-portrait",
    "preview-panorama",
    "preview-correction-context",
    "preview-correction-neighbor",
    "review-overflow",
    "review-change-destination",
    "review-reassigned-empty",
    "review-removed-empty",
    "home-live-covers",
    "album-first",
    "album-next",
    "home-cover-cleared",
)
# Current UI changes affect Home, Sort, Preview and Pair editor. Preserve
# higher-resolution evidence for these plus the key Review entry states.
FOCUSED = {
    "appearance-sort-date-menu-light",
    "appearance-sort-media-menu-light",
    "appearance-sort-options-light",
    "appearance-sort-order-menu-light",
    "appearance-sort-browse-light",
    "appearance-sort-date-menu-dark",
    "appearance-sort-media-menu-dark",
    "appearance-sort-options-dark",
    "appearance-sort-order-menu-dark",
    "appearance-sort-browse-dark",
    "review-other-batch-progress", "review-move-stopping", "review-move-stopped",
    "sort-position-options", "sort-browse-album", "sort-live-new-card",
    "configuration-import-review", "review-confirmation-blocked",
    "date-repair-scope-light",
    "date-repair-correction-light",
    "date-repair-sources-light",
    "date-repair-review-light",
    "date-repair-correction-dark",
    "background-operation-progress", "background-operation-result", "background-trash-progress", "background-trash-result", "home-storage", "similarity-results",
    "similarity-duplicate-files", "similarity-duplicate-priority", "gallery-duplicates-results", "gallery-duplicates-rescan-menu", "gallery-duplicates-source-albums", "similarity-duplicate-folders", "similarity-duplicate-choice", "exclusion-picker-tree",
    "similarity-compare-a", "similarity-compare-b", "similarity-compare-multiple",
    "similarity-difference-overlay-a", "similarity-difference-overlay-split", "similarity-difference-registered", "similarity-compare-from-results", "gallery-compare-selection", "gallery-compare-b", "gallery-compare-correction", "gallery-compare-excluded", "gallery-compare-split", "review-filter-editor",
    "home-entrance-early", "home-entrance-mid", "home-storage-expanded", "home-entrance-settled", "home-entrance-reduced", "home-entrance-reduced-settled",
    "home-populated", "home-single", "editor-single", "home-reordered-pairs", "home-long-name", "home-live-covers", "home-cover-cleared",
    "sort-photo", "sort-undo", "sort-source-albums", "sort-time-filter", "date-month-picker", "date-range-picker", "sort-video-filter", "sort-video-preview", "sort-video-completed", "sort-all-media-filter", "sort-info", "sort-drag-right", "sort-drag-left",
    "sort-return-right", "sort-return-left", "sort-vertical-next",
    "sort-vertical-previous", "sort-diagonal-next",
    "sort-vertical-held-up", "sort-vertical-held-down",
    "keep-held", "trash-held", "keep-settled", "trash-settled",
    "release-next-rest", "release-final-empty", "sort-svg-preview",
    "review-populated", "review-selected", "review-drag-selected", "preview", "preview-zoom",
    "preview-return", "preview-portrait", "preview-panorama", "album-first",
    "album-next", "editor-populated-long", "editor-duplicate-disabled",
    "editor-excluded-source", "settings-exclusions", "settings-exclusion-tree", "exclusion-picker-tree",
}
# Targeted readable full-frame proxies for the exact prior coarse states
# and missing D25 Date Repair states. Never upscale or fabricate pixels.
DETAILED = {
    "sort-group-unavailable",
    "review-destination-groups",
    "review-destination-filtered",
    "operation-history-list",
    "operation-history-expanded",
    "appearance-home-light",
    "appearance-home-dark",
    "appearance-sort-light",
    "appearance-sort-dark",
    "appearance-source-albums-light",
    "appearance-source-albums-dark",
    "appearance-similarity-light",
    "appearance-similarity-dark",
    "appearance-settings-light",
    "appearance-settings-dark",
    "pair-remove-confirmation",
    "pair-remove-orphan-home",
    "appearance-editor-light",
    "appearance-editor-dark",
    "appearance-info-light",
    "appearance-info-dark",
    "appearance-ab-picker-light",
    "appearance-ab-picker-dark",
    "appearance-ab-comparison-light",
    "appearance-ab-comparison-dark",
    "configuration-backup",
    "settings-all-files-access",
    "review-long-name",
    "review-scrolled-before",
    "review-scrolled-return",
    "preview-correction-context",
    "similarity-burst-results",
    "comparison-tools-exact",
    "comparison-tools-burst",
    "comparison-progress-held",
    "comparison-group-actions",
    "settings-exclusion-tree",
    "exclusion-picker-tree",
    "folder-picker-settings",
    "folder-picker-editor",
    "review-multi-selected",
    "review-partial-result",
    "review-partial-retry",
    "review-compact-selected",
    "review-compact-confirmation",
    "review-expanded-selected",
    "review-overflow",
    "review-change-destination",
    "date-repair-empty-light",
    "date-repair-incomplete-reasons",
    "date-repair-empty-large-light",
    "date-repair-correction-large-light",
    "date-repair-correction-large-dark",
    "date-repair-empty-large-dark",
}
if not DETAILED <= set(SCREEN_IDS):
    raise ValueError("Unknown detailed screenshot identity")
SIGNATURE = bytes([137, 80, 78, 71, 13, 10, 26, 10])
MAX_BYTES = 500_000
# Rotated/translucent release frames are less compressible (up to 548 kB
# observed in CI #45408035464). Keep a separate bounded allowance for them.
MAX_RELEASE_EARLY_BYTES = 700_000

selected = (screen_shard(SCREEN_IDS, args.shard) if args.shard else
            tuple(args.only) if args.only else SCREEN_IDS)
if len(set(selected)) != len(selected) or any(key not in SCREEN_IDS for key in selected):
    parser.error("--only requires unique known screen IDs")
prefix = "M07_FOCUSED" if args.only else "M07"
captured = 0
for key in selected:
    filename = f"{DIRECTORY}/{key}.png"
    cmd = subprocess.run(
        ["adb", "exec-out", "cat", filename],
        capture_output=True, timeout=15, check=False
    )
    raw = cmd.stdout
    if cmd.returncode != 0 or not raw.startswith(SIGNATURE):
        if ALLOW_MISSING:
            print(f"{prefix}_PARTIAL_CAPTURE_MISSING={key}", flush=True)
            continue
        raise SystemExit(f"M07 instrumented capture missing/invalid {key}: " +
                         cmd.stderr.decode("utf-8", errors="replace")[:200])
    limit = MAX_RELEASE_EARLY_BYTES if key.startswith("release-") and key.endswith("-early") else MAX_BYTES
    if COMPACT:
        limit = MAX_COMPACT_SOURCE_BYTES
    if not 100 < len(raw) <= limit:
        if ALLOW_MISSING:
            print(f"{prefix}_PARTIAL_CAPTURE_INVALID={key} bytes={len(raw)}", flush=True)
            continue
        raise SystemExit(f"M07 capture size invalid for {key}: {len(raw)}")
    label = key.upper().replace("-", "_")
    if COMPACT:
        emit_compact(f"{prefix}_{label}", raw, focused=key in FOCUSED or key in DETAILED,
                     detailed=key in DETAILED)
    else:
        print(f"{prefix}_{label}_PNG_BASE64_BEGIN", flush=True)
        print(base64.b64encode(raw).decode("ascii"), flush=True)
        print(f"{prefix}_{label}_PNG_BASE64_END", flush=True)
        print(f"{prefix}_{label}_PNG_BYTES={len(raw)}", flush=True)
    captured += 1
if ALLOW_MISSING:
    print(f"{prefix}_PARTIAL_CAPTURE_COUNT={captured}/{len(selected)}", flush=True)

# An assertion failure may preserve a separate native diagnostic screenshot.
# These are never part of SCREEN_IDS, the captured count, or a passing gate.
diagnostic_frames = {
    "connected": ("background-operation-progress", "background-operation-result",
                  "background-trash-progress", "background-trash-result",
                  "appearance-navigation", "review-execute", "video-frame", "home-cover", "sort-held-choice", "sort-ready-stage", "editor-single",
                  "home-initial", "home-awaiting", "home-armed", "review-scrolled-return",
                  "review-rotation-selection", "sort-video-terminal", "sort-browse-removal"),
    "connected-extra": ("pair-editor-navigation", "pair-editor-fields", "review-expanded-selected", "review-compact-confirmation", "review-select-all", "review-execute",
                        "similarity-duplicate-inventory", "similarity-zoom-a", "similarity-zoom-b", "similarity-identity", "comparison-confirm", "review-checked-tiles", "gallery-compare-split", "gallery-compare-back",
                        "similarity-heatmap-back", "similarity-heatmap-home", "similarity-results-transition", "similarity-difference-state", "similarity-hold-release",
                        "date-repair-sources-light", "date-repair-correction-dark"),
}
if ALLOW_MISSING and args.shard in diagnostic_frames:
    for key in diagnostic_frames[args.shard]:
        try:
            cmd = subprocess.run(["adb", "exec-out", "cat", f"{DIRECTORY}/{key}-diagnostic.png"],
                                 capture_output=True, timeout=15, check=False)
            raw = cmd.stdout
            if cmd.returncode or not raw.startswith(SIGNATURE):
                continue
            label = "M07_DIAGNOSTIC_" + key.upper().replace("-", "_")
            if COMPACT and 100 < len(raw) <= MAX_COMPACT_SOURCE_BYTES:
                emit_compact(label, raw, focused=True)
            elif not COMPACT and 100 < len(raw) <= MAX_BYTES:
                print(f"{label}_PNG_BASE64_BEGIN", flush=True)
                print(base64.b64encode(raw).decode("ascii"), flush=True)
                print(f"{label}_PNG_BASE64_END", flush=True)
        except (OSError, subprocess.SubprocessError, ValueError) as exc:
            print(f"M07_DIAGNOSTIC_UNAVAILABLE={key}: {exc}", flush=True)
