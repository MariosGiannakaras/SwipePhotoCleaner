import com.marios.swipephotocleaner.core.SwipeAxis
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
    check(SwipeGesturePolicy.classify(5f, -220f, 1080f, 2400f) == SwipeRelease.NEXT)
    check(SwipeGesturePolicy.classify(5f, 220f, 1080f, 2400f) == SwipeRelease.PREVIOUS)
    check(SwipeGesturePolicy.classify(400f, -80f, 800f, 1600f, SwipeAxis.VERTICAL) == SwipeRelease.CANCEL)
    check(SwipeGesturePolicy.axis(300f, 310f, 800f, 1600f) == null)
    println("PASS: 12 SwipeGesturePolicy assertions")
}
