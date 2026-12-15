package com.marios.swipephotocleaner.data

/** Exercise the real direct-command helper without depending on a shell interpreter. */
internal fun verifyRepairScreenCaptureContract(): Int {
    val dir = "/data/local/tmp/SwipePhotoCleanerD24"
    val label = "date-running"
    val file = "$dir/$label.png"
    val expected = listOf("mkdir -p $dir", "rm -f $file", "stat -c %s $file", "screencap -p $file", "stat -c %s $file")
    var count = 0
    fun exercise(before: String, after: String, success: Boolean) {
        val calls = mutableListOf<String>()
        val result = runCatching { captureRepairScreenFile(label) { command ->
            check(command == expected[calls.size])
            check(command.none { it in "&;|<>`\n" })
            calls += command
            when (calls.size) { 3 -> before; 5 -> after; else -> "" }
        } }
        check(result.isSuccess == success) { "$before -> $after: $result" }
        check(calls.size == if (before.trim().isNotEmpty()) 3 else 5)
        count++
    }
    exercise("", "101\n", true)
    exercise("", "16000000\r\n", true)
    for (after in listOf("", "0", "100", "-1", "16000001", "not-a-size", "101\n102", "9223372036854775808")) exercise("", after, false)
    exercise("500", "500", false)
    for (invalid in listOf("", "../../escape", "date;echo", "date running", "date--running", "date-running\n", "-date", "date-", "DATE")) {
        check(runCatching { captureRepairScreenFile(invalid) { error("Must not execute invalid label") } }.exceptionOrNull() is IllegalArgumentException)
        count++
    }
    return count
}
