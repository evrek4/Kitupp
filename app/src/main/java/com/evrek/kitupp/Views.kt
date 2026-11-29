package com.evrek.kitupp

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min

/** Genişliğe göre 3:4 oranında yükseklik alan görsel (kitap kapağı). */
class RatioImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {
    var ratio = 4f / 3f
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        val h = (w * ratio).toInt()
        setMeasuredDimension(w, h)
    }
}

/** Yakınlaştırılabilir sayfa görüntüsü: iki parmakla yakınlaştırma, çift dokunma, kaydırma. */
class ZoomImageView(context: Context) : AppCompatImageView(context) {

    /** Tek dokunuşta ekran genişliğine göre x oranı (0..1) */
    var onTap: ((Float) -> Unit)? = null

    private val m = Matrix()
    private val values = FloatArray(9)
    private var zoom = 1f

    val isZoomed: Boolean get() = zoom > 1.02f

    init {
        scaleType = ImageView.ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        val s = min(width / dw, height / dh)
        zoom = 1f
        m.reset()
        m.postScale(s, s)
        m.postTranslate((width - dw * s) / 2f, (height - dh * s) / 2f)
        imageMatrix = m
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val target = (zoom * detector.scaleFactor).coerceIn(1f, 6f)
            val f = target / zoom
            zoom = target
            m.postScale(f, f, detector.focusX, detector.focusY)
            clamp()
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke(if (width > 0) e.x / width else 0.5f)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isZoomed) fit() else {
                val f = 2.5f
                zoom = f
                m.postScale(f, f, e.x, e.y)
                clamp()
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!isZoomed) return false
            m.postTranslate(-distanceX, -distanceY)
            clamp()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestures.onTouchEvent(event)
        val busy = isZoomed || event.pointerCount > 1 || scaleDetector.isInProgress
        parent?.requestDisallowInterceptTouchEvent(busy)
        return true
    }

    private fun clamp() {
        val d = drawable ?: return
        m.getValues(values)
        val s = values[Matrix.MSCALE_X]
        val tx = values[Matrix.MTRANS_X]
        val ty = values[Matrix.MTRANS_Y]
        val cw = d.intrinsicWidth * s
        val ch = d.intrinsicHeight * s
        val nx = if (cw <= width) (width - cw) / 2f else tx.coerceIn(width - cw, 0f)
        val ny = if (ch <= height) (height - ch) / 2f else ty.coerceIn(height - ch, 0f)
        m.postTranslate(nx - tx, ny - ty)
        imageMatrix = m
    }
}
