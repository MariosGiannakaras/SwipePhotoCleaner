#!/usr/bin/env python3
"""Exact disjoint connected shards for disposable Android 17 emulators."""
import argparse
from pathlib import Path
import re

SCREEN_LANES = ("connected", "connected-extra")
LANES = (*SCREEN_LANES, "motion")
MOTION_CLASS = "com.marios.swipephotocleaner.ui.RealSwipeReleaseDeviceTest"
# Keep provider performance and A09/A10 in the first lane. The second
# owns these 23 MediaStore methods plus SwipeRelease and Similarity.
EXTRA_MEDIA_METHODS = {
    "thirdPartyOwnedMediaRequiresSystemWriteConsentAndPreservesBytes",
    "foreignOwnerTwoOfThreeWriteConsentMovesOnlyApprovedSubset",
    "thirdPartyOwnedSystemTrashCancelPreservesOriginalAndQueue",
    "thirdPartyOwnedSystemTrashApprovalAndRestorePreservesOriginal",
    "modernMediaFormatsDecodeAndMoveWithoutReencoding",
    "realMediaProviderMovesOwnedJpegWithoutRewritingBytes",
    "realProviderCollisionPreservesExistingImageAndRenamesOnlyIncoming",
    "realProviderExifCollisionUsesOriginalWallClockAndNumberedSuffix",
    "interruptedJournalReconcilesOnlyIntactSourceAndKeepsRenamedUnverified",
    "reopenedDiskJournalSeparatesMovedRetryableAndUnsafeSources",
    "twoFolderPairsAndKeepTrashShareOneQueueWithoutCrossModeDuplicates",
    "actualHomeAndReviewKeepTwoPairsAndTrashQueuesSeparatedAfterRelaunch",
    "phaseTwoPickerExclusionsAndHighContrastMultiSelectScreens",
    "phaseTwoReviewMenuAndAspectRatioPreviewsPreserveOriginals",
    "phaseTwoRealPartialMoveResultRetainsFailedSelection",
    "editedPairKeepsOldPendingDestinationAfterActivityRelaunch",
    "pairEditorUiPreservesQueuedOldDestinationAcrossRestart",
    "settingsExclusionFiltersNestedPhotosButStillAllowsTargetFolder",
    "settingsTreeCanIncludeAndReexcludeOneSubtreeWithoutMutatingMedia",
    "approvedSubsetAfterReopeningDiskQueueLeavesThirdPhotoPending",
    "externalRenameBeforeExecutionIsRejectedWithoutChangingLocation",
    "externalRenameAtDurableBoundaryRejectsMoveWithoutChangingSourceBytes",
    "newlyOccupiedDestinationAtDurableBoundaryPreservesBothImagesAndAllowsRetry",
}
EXTRA_CLASSES = {
    "com.marios.swipephotocleaner.ui.SwipeReleaseDeviceTest",
    "com.marios.swipephotocleaner.data.SimilarityDeviceTest",
}
MEDIA_STORE = "com.marios.swipephotocleaner.data.MediaStoreDeviceTest"
EXTRA_SCREEN_IDS = {
    "system-write-cancel",
    "system-write-approve",
    "system-trash-cancel",
    "system-trash-approve",
    "trash-review",
    "trash-selected",
    "trash-confirmation",
    "trash-return-selected",
    "review-destination-groups",
    "review-destination-filtered",
    "settings-exclusions",
    "folder-picker-settings",
    "folder-picker-editor",
    "review-multi",
    "review-multi-selected",
    "review-filter-editor",
    "review-compact-selected",
    "review-compact-confirmation",
    "review-expanded-selected",
    "preview-portrait",
    "preview-panorama",
    "review-overflow",
    "review-change-destination",
    "review-reassigned-empty",
    "review-removed-empty",
    "review-partial-result",
    "review-partial-retry",
    "editor-populated-long",
    "editor-duplicate-disabled",
    "editor-excluded-source",
    "exclusion-picker-tree",
    "settings-exclusion-tree",
    "sort-vertical-held-up",
    "sort-vertical-held-down",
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
    "gallery-duplicates-results",
    "gallery-duplicates-rescan-menu",
    "gallery-duplicates-source-albums",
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
}

# These cases require separate instrumentation phases and are not part of
# the connected Gradle suite; recovery/upgrade workflows own their execution.
CONNECTED_EXCLUDED_CLASSES = {
    "com.marios.swipephotocleaner.data.SelectedPhotosDeviceTest",
    "com.marios.swipephotocleaner.data.ReleaseUpgradeDeviceTest",
    "com.marios.swipephotocleaner.data.ReleaseUpgradeLegacyStageTest",
}

def source_inventory(sources, exclude_classes=CONNECTED_EXCLUDED_CLASSES):
    expected = set()
    for path in sorted([*sources.rglob("*Test.kt"), *sources.rglob("*Test.java")]):
        text = path.read_text(encoding="utf-8")
        annotations = re.findall(r"(?m)^\s*@Test\b", text)
        if not annotations:
            continue
        if path.suffix == ".java":
            package = re.search(r"(?m)^package\s+([\w.]+)\s*;\s*$", text)
            methods = re.findall(r"(?m)^\s*@Test\s+public\s+void\s+(\w+)\s*\(", text)
        else:
            package = re.search(r"(?m)^package\s+([\w.]+)\s*$", text)
            methods = re.findall(r"(?m)^\s*@Test\s+fun\s+(\w+)\s*\(", text)
        if not package or len(methods) != len(annotations) or len(set(methods)) != len(methods):
            raise ValueError(f"Cannot enumerate all JUnit methods in {path.name}")
        cls = package.group(1) + "." + path.stem
        if cls not in exclude_classes:
            expected.update((cls, method) for method in methods)
    if not expected:
        raise ValueError("Empty JUnit test inventory")
    return expected

def test_shard(expected, lane):
    if lane not in LANES:
        raise ValueError(f"Unknown connected lane: {lane}")
    extra = {(cls, method) for cls, method in expected
             if cls in EXTRA_CLASSES or (cls == MEDIA_STORE and method in EXTRA_MEDIA_METHODS)}
    motion = {(cls, method) for cls, method in expected if cls == MOTION_CLASS}
    if (len(expected) != 74 or len(extra) != 31 or
            motion != {(MOTION_CLASS, "acceptedReleaseShowsDistinctRealTimeBlendedFrames")} or
            len(expected - extra - motion) != 42 or extra & motion):
        raise ValueError(f"Unexpected connected test inventory: total={len(expected)} extra={len(extra)}")
    if {method for cls, method in extra if cls == MEDIA_STORE} != EXTRA_MEDIA_METHODS:
        raise ValueError("Second lane MediaStore methods changed")
    if {cls for cls, _ in extra if cls != MEDIA_STORE} != EXTRA_CLASSES:
        raise ValueError("Second lane class inventory changed")
    return motion if lane == "motion" else extra if lane == "connected-extra" else expected - extra - motion

def screen_shard(screen_ids, lane):
    if lane not in LANES:
        raise ValueError(f"Unknown connected lane: {lane}")
    if len(screen_ids) != 189 or len(set(screen_ids)) != 189 or not EXTRA_SCREEN_IDS <= set(screen_ids):
        raise ValueError("Unexpected connected screenshot inventory")
    if lane == "motion":
        return ()  # physical temporal evidence has its own strict recorder oracles
    return tuple(key for key in screen_ids if (key in EXTRA_SCREEN_IDS) == (lane == "connected-extra"))

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("lane", choices=LANES)
    p.add_argument("--sources", type=Path, default=Path("app/src/androidTest/java"))
    args = p.parse_args()
    print(",".join(f"{cls}#{method}" for cls, method in sorted(test_shard(source_inventory(args.sources), args.lane))))
