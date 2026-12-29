package org.aerovision.ledtest

enum class Role { GLASSES, ATLAS, HR, WIFI, SESSION }
enum class Link { DISCONNECTED, SEARCHING, CONNECTED }
enum class Session { IDLE, RECORDING, PAUSED, SAVED }

/** Manual/synthetic status inputs for isolated LED testing, not production connection sources. */
data class LedInputs(val links: Map<Role, Link> = emptyMap(), val session: Session = Session.IDLE,
                     val pendingUploads: Long? = 0) {
    init { require(pendingUploads == null || pendingUploads >= 0) }
    fun rgb(now: Long, brightness: Int = 32, halfPeriod: Long = 500,
            order: List<Role> = Role.entries.toList()): IntArray {
        require(now >= 0 && brightness in 0..255 && halfPeriod in 100..2000)
        require(order.size == 5 && order.toSet() == Role.entries.toSet())
        return order.map { role ->
            val color = if (role == Role.SESSION) when(session) {
                Session.IDLE -> 0; Session.RECORDING -> 0x00ff00; Session.PAUSED -> 0xff8000; Session.SAVED -> 0xff0000
            } else when(links[role] ?: Link.DISCONNECTED) {
                Link.CONNECTED -> if (role == Role.WIFI && pendingUploads != 0L) 0xff8000 else 0x00ff00
                Link.DISCONNECTED -> 0xff0000
                Link.SEARCHING -> if (now / halfPeriod % 2L == 0L) 0xff8000 else 0
            }
            scale(color, brightness)
        }.toIntArray()
    }
}
fun scale(rgb: Int, brightness: Int): Int = org.aerovision.hub.scalePixel(rgb, brightness)

fun deliverSmiFrame(frame: ShortArray, write: (ShortArray) -> Unit) =
    org.aerovision.hub.deliverSmiFrame(frame, write)
