package com.anas.camera

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * The root layout, with the touch stream exposed.
 *
 * The viewfinder zoom used to hang off an OnTouchListener on this view. A listener on a
 * parent only runs after every child has declined the event, and returning false from it
 * means the root never becomes the touch target for the rest of the gesture, so the scale
 * detector only ever received ACTION_DOWN and never the second finger. That is why the
 * pinch did nothing. Overriding dispatchTouchEvent hands every event to the gesture handler
 * before anything else can take it, whatever is under his finger.
 */
class ZoomRoot(context: Context) : FrameLayout(context) {

    var onGesture: ((MotionEvent) -> Unit)? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onGesture?.invoke(ev)
        return super.dispatchTouchEvent(ev)
    }
}
