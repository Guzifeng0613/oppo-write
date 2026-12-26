package com.guzifeng.oppowrite.ink

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import com.guzifeng.oppowrite.data.InkStroke
import java.util.IdentityHashMap

/** Cache paths in PDF points, so zooming and every new input sample reuse completed handwriting. */
internal class PageInkDrawing {
    private val paint = BallpointStroke.createPenPaint(0, 1f)
    private val paths = IdentityHashMap<InkStroke, Path>()

    fun reset() = paths.clear()
    fun remove(stroke: InkStroke) { paths.remove(stroke) }

    /** The supplied canvas already maps page points to the target bitmap or preview. */
    fun draw(canvas: Canvas, strokes: List<InkStroke>, minWidth: Float = 0.1f) {
        for (i in strokes.indices) {
            val stroke = strokes[i]
            val points = stroke.points
            if (points.isEmpty() || stroke.isNormalized) continue
            paint.color = stroke.color
            paint.strokeWidth = stroke.widthPt.coerceAtLeast(minWidth)
            if (points.size == 1) {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(points[0].x, points[0].y, paint.strokeWidth / 2, paint)
                paint.style = Paint.Style.STROKE
            } else {
                val path = paths.getOrPut(stroke) { BallpointStroke.buildSmoothPath(points) }
                canvas.drawPath(path, paint)
            }
        }
    }
}
