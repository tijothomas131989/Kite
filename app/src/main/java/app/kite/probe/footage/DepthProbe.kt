package app.kite.probe.footage

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.RoadScale
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * First on-device step of the measured-depth world (D93, REALITY-PLAN V3.2): at a few moments
 * of a video, all twelve flat views go through the depth model and get their metric scale from
 * the road. Nothing is drawn from it yet; the log shows the device's speed and whether the road
 * fit holds on real footage, which decides the world builder's settings (V3.3).
 *
 * Buffers and road tables are made once (rule 7).
 */
class DepthProbe(private val model: DepthModel) {
    private val rgba = ByteBuffer.allocateDirect(DepthModel.N * 4).order(ByteOrder.nativeOrder())
    private val disp = FloatArray(DepthModel.N)
    private val cap = (DepthViews.W / STRIDE + 1) * (DepthViews.H / STRIDE + 1)
    private val idx = Array(DepthViews.ALL.size) { IntArray(cap) }
    private val invZ = Array(DepthViews.ALL.size) { FloatArray(cap) }
    private val count = IntArray(DepthViews.ALL.size) { DepthViews.ALL[it].roadPixels(STRIDE, idx[it], invZ[it]) }
    private val fit = RoadScale(cap)
    private val line = StringBuilder(512)

    var moments = 0; private set
    var fitted = 0; private set
    var viewsRun = 0; private set
    var modelMs = 0L; private set

    /** Runs every view on the frame [gl] holds now (video time [sec]) and logs one line. */
    fun probe(gl: GlFrames, sec: Double) {
        val started = System.nanoTime()
        var ok = 0; var minMs = Long.MAX_VALUE; var maxMs = 0L; var sumMs = 0L
        line.setLength(0)
        for (i in DepthViews.ALL.indices) {
            val v = DepthViews.ALL[i]
            gl.view(v, rgba)
            model.run(rgba, disp)
            val ms = model.lastMs
            sumMs += ms; if (ms < minMs) minMs = ms; if (ms > maxMs) maxMs = ms
            line.append(' ').append(QuadRig.CAMS[v.camIndex].name[0].uppercaseChar()).append(v.yawDeg.toInt()).append('=')
            if (fit.fit(disp, idx[i], invZ[i], count[i])) {
                ok++
                line.append("%.2f/%d%%/%.1f%%".format(fit.s, (fit.agree * 100).toInt(), fit.spread * 100))
                // Nearest thing standing on the road in this view: road pixels well above the road line.
                var near = Float.MAX_VALUE
                val ix = idx[i]; val iz = invZ[i]
                for (k in 0 until count[i]) {
                    val d = disp[ix[k]]
                    if (d > fit.s * iz[k] * 1.25f + fit.b) { val z = fit.depth(d); if (z > 0f && z < near) near = z }
                }
                if (near < Float.MAX_VALUE) line.append("/near %.1f m".format(near))
            } else {
                line.append(if (count[i] < RoadScale.MIN_PIXELS) "no road" else "no fit")
            }
        }
        val n = DepthViews.ALL.size
        moments++; fitted += ok; viewsRun += n; modelMs += sumMs
        val total = (System.nanoTime() - started) / 1_000_000
        AppLog.i(
            "depth",
            "At %.1f s: road scale in %d of %d views; model %d ms a view (%d to %d), %d ms in all.%s"
                .format(sec, ok, n, sumMs / n, minMs, maxMs, total, line),
        )
    }

    companion object {
        /** Every 4th pixel each way is enough to fit the road line (about 4 000 pixels a view). */
        const val STRIDE = 4

        /** Video moments to probe, as shares of the video's length. */
        val AT = floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f)
    }
}
