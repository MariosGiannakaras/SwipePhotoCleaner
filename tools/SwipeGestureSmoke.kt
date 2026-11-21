import com.marios.swipephotocleaner.core.SwipeGesturePolicy
import com.marios.swipephotocleaner.core.SwipeRelease

fun main() {
    check(SwipeGesturePolicy.classify(-250f, 0f, 800f, 1000f) == SwipeRelease.LEFT)
    check(SwipeGesturePolicy.classify(250f, 0f, 800f, 1000f) == SwipeRelease.RIGHT)
    check(SwipeGesturePolicy.classify(0f, -150f, 800f, 1000f) == SwipeRelease.NEXT)
    check(SwipeGesturePolicy.classify(0f, 150f, 800f, 1000f) == SwipeRelease.PREVIOUS)
    check(SwipeGesturePolicy.classify(70f, 20f, 800f, 1000f) == SwipeRelease.CANCEL)
    check(SwipeGesturePolicy.classify(176f, 0f, 800f, 1000f) == SwipeRelease.CANCEL)
    check(SwipeGesturePolicy.classify(230f, 300f, 800f, 1000f) == SwipeRelease.PREVIOUS)
    check(SwipeGesturePolicy.classify(Float.NaN, 0f, 800f, 1000f) == SwipeRelease.CANCEL)
    println("PASS: 8 SwipeGesturePolicy assertions")
}
