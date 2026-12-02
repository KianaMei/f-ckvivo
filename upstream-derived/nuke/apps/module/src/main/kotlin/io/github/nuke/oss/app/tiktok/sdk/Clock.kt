package io.github.nuke.oss.app.tiktok.sdk

// A duration as h:mm:ss, or m:ss under an hour.
internal fun clockText(millis: Long): String {
    val seconds = millis / 1000
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    val sb = StringBuilder(8)
    if (h > 0) {
        sb.append(h).append(':')
        if (m < 10) sb.append('0')
        sb.append(m)
    } else {
        sb.append(m)
    }
    sb.append(':')
    if (s < 10) sb.append('0')
    sb.append(s)
    return sb.toString()
}
