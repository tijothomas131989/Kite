import app.kite.probe.domain.usecase.FootageMotion
import java.io.File
fun main(args: Array<String>) {
    val all = File(args[0]).readBytes(); val fs = FootageMotion.W * FootageMotion.H; val n = all.size / fs
    val m = FootageMotion(); val buf = ByteArray(fs)
    File(args[1]).printWriter().use { w ->
        w.println("frame,t,x,y,h,v,yaw,conf")
        for (k in 0 until n) {
            System.arraycopy(all, k * fs, buf, 0, fs); m.push(buf, k / 25.0)
            w.println("$k,${k/25f},${m.x},${m.y},${m.headingDeg},${m.speedMps},${m.yawDps},${m.confidence}")
        }
    }
}
