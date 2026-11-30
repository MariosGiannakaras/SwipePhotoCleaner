import com.marios.swipephotocleaner.core.MediaSafety
import com.marios.swipephotocleaner.core.QueuedMediaSource
import com.marios.swipephotocleaner.core.ObservedMediaSource

fun main() {
    val queued = QueuedMediaSource("external_primary", "DCIM/Camera/", "test.jpg", 1730000000000L, size = 100L)
    val now = ObservedMediaSource("external_primary", "DCIM/Camera/", "test.jpg", 1730000000000L, false, size = 100L)
    val destination = "Pictures/Sorted/"
    check(MediaSafety.rejectMove(queued, now, destination) == null)
    check(MediaSafety.rejectMove(queued, now.copy(path = destination), destination) != null)
    check(MediaSafety.rejectMove(queued, now.copy(name = "changed.jpg"), destination) != null)
    check(MediaSafety.rejectMove(queued, now.copy(volume = "external_sd"), destination) != null)
    check(MediaSafety.rejectMove(queued, now.copy(modifiedMs = 1730000001000L), destination) != null)
    check(MediaSafety.rejectMove(queued, now.copy(trashed = true), destination) != null)
    check(MediaSafety.rejectMove(queued.copy(modifiedMs = null), now, destination) != null)
    check(MediaSafety.rejectMove(queued, now.copy(modifiedMs = null), destination) != null)
    check(MediaSafety.rejectMove(queued.copy(path = destination),
        now.copy(path = destination), destination) != null)
    check(MediaSafety.rejectMove(queued.copy(size = 100L),
        now.copy(size = 200L), destination)?.contains("size changed") == true)
    check(MediaSafety.rejectMove(queued.copy(size = 100L),
        now.copy(size = 100L), destination) == null)
    check(MediaSafety.rejectMove(queued.copy(size = null),
        now.copy(size = 200L), destination) != null)
    println("PASS: 12 MediaSafety assertions")
}
