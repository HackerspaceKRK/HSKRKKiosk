package dog.alu.hskrkkiosk

import android.util.Log
import java.util.concurrent.Executors

/**
 * Controls the two side RGB LED driver chips (SN3731 / IS31FL3731-compatible, I²C addr 0x74) via
 * root. The vendor daemon (`solaborate.partner.leds.color`) only offers a few preset colours, so
 * for per-LED control we poke the chips directly with `i2cset -f` (the kernel driver holds the bus,
 * hence `-f`; toybox needs the trailing `b` byte-mode marker).
 *
 * Each chip is one frame of an IS31FL3731 matrix: 144 PWM channels at registers 0x24..0xB3. The
 * page-select register 0xFD switches between the function page (0x0B) and frame page 0 (0x00).
 *
 * Chip numbering exposed to JS: chip **1** = I²C bus 6, chip **2** = I²C bus 7.
 */
object LedController {

    private const val TAG = "LedController"
    private const val ADDR = "0x74"
    private const val MAX_CHANNEL = 143
    private const val PWM_BASE = 0x24

    /** Maps the JS-facing chip number to its I²C bus. */
    private val busForChip = mapOf(1 to 6, 2 to 7)

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "led-ctl").apply { isDaemon = true }
    }

    /** Chips that have already had their one-time init sequence run. */
    private val initialized = HashSet<Int>()

    /** A single PWM write: [chip] (1 or 2), [channel] (0..143), [value] (0..255). */
    data class Write(val chip: Int, val channel: Int, val value: Int)

    /**
     * Applies a batch of per-channel PWM writes in one root invocation. Writes are grouped by chip;
     * each chip is initialised (out of shutdown, picture mode, all LEDs enabled) on first use.
     * Invalid chips/channels are skipped.
     */
    fun setChannels(writes: List<Write>) {
        if (writes.isEmpty()) return
        io.execute {
            val byChip = writes.groupBy { it.chip }
            val cmds = StringBuilder()
            for ((chip, chipWrites) in byChip) {
                val bus = busForChip[chip]
                if (bus == null) {
                    Log.w(TAG, "unknown chip $chip")
                    continue
                }
                if (initialized.add(chip)) appendInit(cmds, bus)
                // Make sure we're on frame page 0 before writing PWM registers.
                appendSet(cmds, bus, 0xFD, 0x00)
                for (w in chipWrites) {
                    if (w.channel !in 0..MAX_CHANNEL) {
                        Log.w(TAG, "channel ${w.channel} out of range")
                        continue
                    }
                    appendSet(cmds, bus, PWM_BASE + w.channel, w.value.coerceIn(0, 255))
                }
            }
            if (cmds.isEmpty()) return@execute
            RootShell.exec(cmds.toString())
            Log.i(TAG, "wrote ${writes.size} LED channel(s)")
        }
    }

    /** One-time per-chip init: leave shutdown, picture mode, display frame 0, enable all 144 LEDs. */
    private fun appendInit(cmds: StringBuilder, bus: Int) {
        appendSet(cmds, bus, 0xFD, 0x0B)  // function page
        appendSet(cmds, bus, 0x0A, 0x01)  // shutdown reg: normal operation
        appendSet(cmds, bus, 0x00, 0x00)  // config reg: picture mode
        appendSet(cmds, bus, 0x01, 0x00)  // picture display reg: frame 0
        appendSet(cmds, bus, 0xFD, 0x00)  // frame page 0
        // LED on/off enable bits: regs 0x00..0x11 (18 bytes) = all on.
        for (reg in 0x00..0x11) appendSet(cmds, bus, reg, 0xFF)
    }

    private fun appendSet(cmds: StringBuilder, bus: Int, reg: Int, value: Int) {
        cmds.append("i2cset -f -y ")
            .append(bus).append(' ')
            .append(ADDR).append(' ')
            .append("0x").append(Integer.toHexString(reg)).append(' ')
            .append("0x").append(Integer.toHexString(value)).append(" b\n")
    }
}
