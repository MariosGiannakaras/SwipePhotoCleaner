package com.marios.swipephotocleaner.data

/** UiAutomation invokes a process directly, not a shell interpreter. Each
 * command must complete separately; a missing/stale/oversize frame fails. */
internal fun captureRepairScreenFile(label: String, execute: (String) -> String) {
    require(label.matches(Regex("[a-z]+(?:-[a-z]+)*")))
    val directory = "/data/local/tmp/SwipePhotoCleanerD24"
    val file = "$directory/$label.png"
    execute("mkdir -p $directory")
    execute("rm -f $file")
    check(execute("stat -c %s $file").trim().isEmpty()) { "Stale actual repair screen $label" }
    execute("screencap -p $file")
    val size = execute("stat -c %s $file").trim().toLongOrNull()
    check(size != null && size in 101L..16_000_000L) {
        "Missing or invalid actual repair screen $label: size=$size"
    }
}
