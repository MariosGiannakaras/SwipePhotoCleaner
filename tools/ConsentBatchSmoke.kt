import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.ConsentRow

fun main() {
    val a = ConsentRow("photo:a", "folder", "Pictures/Keep/", "pending")
    val b = ConsentRow("photo:b", "folder", "Pictures/Keep/", "failed")
    val approved = setOf(a.photoUri, b.photoUri)
    fun passes(uris: Set<String> = approved, trash: Boolean = false,
               destination: String? = "Pictures/Keep/", rows: List<ConsentRow> = listOf(a, b)) =
        ConsentBatch.isUnchanged(uris, trash, destination, rows)
    check(passes())
    check(passes(rows = listOf(b, a)))
    check(!passes(uris = emptySet(), rows = emptyList()))
    check(!passes(rows = listOf(a)))
    check(!passes(rows = listOf(a, a)))
    check(!passes(rows = listOf(a, b.copy(photoUri = "photo:c"))))
    check(!passes(rows = listOf(a, b.copy(operationState = "in_flight"))))
    check(!passes(rows = listOf(a, b.copy(operationState = "unknown"))))
    check(!passes(rows = listOf(a, b.copy(destinationPath = "Pictures/Other/"))))
    check(!passes(destination = "Pictures/Other/"))
    check(!passes(destination = null))
    check(!passes(rows = listOf(a, b.copy(target = "trash", destinationPath = null))))
    val trash = listOf(a.copy(target = "trash", destinationPath = null),
                       b.copy(target = "trash", destinationPath = null))
    check(passes(trash = true, destination = null, rows = trash))
    check(!passes(trash = true, destination = null, rows = listOf(a, trash.last())))
    check(!passes(trash = true, destination = null, rows = listOf(trash.first(), b)))
    check(!passes(rows = listOf(a.copy(operationState = "completed"), b)))
    println("PASS: 16 consent-batch assertions")
}
