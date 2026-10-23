package openkamigami.controller

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import openkamigami.control.DriveInput
import kotlin.math.min

/** A density-independent pad that owns its touch until release or cancellation. */
class DrivePadView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var onInput: (DriveInput) -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var input = DriveInput(0f, 0f)
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private val density = resources.displayMetrics.density
    private val radius get() = min(width, height) * 0.43f

    fun release() {
        val wasPressed = pointerId != MotionEvent.INVALID_POINTER_ID
        pointerId = MotionEvent.INVALID_POINTER_ID
        input = DriveInput(0f, 0f)
        parent?.requestDisallowInterceptTouchEvent(false)
        if (wasPressed) onInput(input)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        paint.style = Paint.Style.FILL
        paint.color = context.getColor(R.color.page)
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.color = context.getColor(R.color.line)
        canvas.drawCircle(cx, cy, radius, paint)
        canvas.drawLine(cx - radius * 0.7f, cy, cx + radius * 0.7f, cy, paint)
        canvas.drawLine(cx, cy - radius * 0.7f, cx, cy + radius * 0.7f, paint)
        paint.style = Paint.Style.FILL
        paint.color = context.getColor(if (isEnabled) R.color.primary else R.color.disabled_ink)
        canvas.drawCircle(cx + input.turn * radius, cy - input.forward * radius, radius * 0.29f, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Ignore touches outside the circle so this part of the card can scroll.
                if (Math.hypot((event.x - width / 2f).toDouble(), (event.y - height / 2f).toDouble()) > radius) return false
                pointerId = event.getPointerId(0)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                release()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointerId) release()
                return true
            }
        }
        val index = event.findPointerIndex(pointerId)
        if (index < 0) { release(); return true }
        input = DriveInput(
            forward = (-(event.getY(index) - height / 2f) / radius).coerceIn(-1f, 1f),
            turn = ((event.getX(index) - width / 2f) / radius).coerceIn(-1f, 1f),
        )
        onInput(input)
        invalidate()
        return true
    }

    override fun onDetachedFromWindow() { release(); super.onDetachedFromWindow() }
    override fun performClick(): Boolean { super.performClick(); return true }
}
