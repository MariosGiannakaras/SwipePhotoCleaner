import com.marios.swipephotocleaner.core.CollisionNames
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.SortCursor
import com.marios.swipephotocleaner.core.SortKey

/** Runs with plain Kotlin/JVM, no Android SDK or personal media. */
fun main() {
    check(FolderRules.normalize("Travel") == "Pictures/Travel/")
    check(FolderRules.normalize("DCIM/Camera/") == "DCIM/Camera/")
    check(FolderRules.normalize("Download/MyPictures/") == "Download/MyPictures/")
    check(FolderRules.normalize("Download/") == "Download/")
    check(FolderRules.normalize("Screenshots/") == "Screenshots/")
    check(FolderRules.normalize("../DCIM") == null)
    check(FolderRules.normalize("/storage/emulated/0/DCIM") == null)
    check(FolderRules.normalize("Pictures/a:b") == null)
    check(FolderRules.isWithin("DCIM/Camera/Trip/", "DCIM/Camera/"))
    check(FolderRules.isWithin("dcim/CAMERA/Trip/", "DCIM/Camera/"))
    check(FolderRules.sameDirectory("Pictures/Sorted/", "pictures/SORTED"))
    check(!FolderRules.sameDirectory("Pictures/Sorted/", "Pictures/Sorted2/"))
    check(!FolderRules.isWithin("DCIM/Camera2/", "DCIM/Camera/"))
    check(!FolderRules.isVisibleSource(
        "DCIM/Camera/", "Pictures/L/", "Pictures/R/",
        false, false, listOf("DCIM/")
    ))
    check(FolderRules.isVisibleSource(
        "DCIM/Camera/", "Pictures/L/", "Pictures/R/",
        false, false, emptyList()
    ))
    val occupied = mutableSetOf("photo.jpg")
    val collision = CollisionNames.pick("photo.jpg", 1000, null) { it in occupied }
    check(collision != "photo.jpg" && collision.endsWith(".jpg"))
    occupied.add(collision)
    val nextCollision = CollisionNames.pick("photo.jpg", 1000, null) { it in occupied }
    check(nextCollision != collision && nextCollision.endsWith("_2.jpg"))
    check(CollisionNames.pick("unique.jpg", null, null) { it in occupied } == "unique.jpg")
    check(CollisionNames.exifStamp("2024:02:29 11:22:33") == "20240229_112233")
    check(CollisionNames.exifStamp("2023:02:29 11:22:33") == null)
    check(CollisionNames.pick("photo.jpg", null, null,
        originalStamp = "20240229_112233") { it == "photo.jpg" } == "photo_20240229_112233.jpg")
    val ordered = listOf(SortKey(300, 3), SortKey(200, 2), SortKey(100, 1))
    check(SortCursor.nextIndex(ordered, SortKey(250, 99)) == 1)
    check(SortCursor.nextIndex(ordered, SortKey(100, 1)) == 2)
    check(SortCursor.nextIndex(ordered, SortKey(50, 5)) == 3)
    check(SortCursor.nextIndex(ordered, SortCursor.END) == ordered.size)
    check(SortCursor.nextIndex(ordered, null) == 0)
    check(SortCursor.nextIndex(listOf(ordered[0]), ordered[1]) == 1)
    println("PASS: 27 core assertions")
}
