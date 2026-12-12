package com.droiddeck.launcher.session

import android.content.Context
import com.droiddeck.launcher.power.FanMode
import com.droiddeck.launcher.power.HardwareProbe
import com.droiddeck.launcher.power.PowerConfig
import com.droiddeck.launcher.power.PowerManager
import com.droiddeck.launcher.power.PowerMode
import com.droiddeck.launcher.power.PowerStore

/**
 * Root fork: the agent's clock limits (GPU MHz, CPU and prime share in percent) as Power settings. Power keeps a
 * custom ceiling per resource as an index into its frequency steps, so the limits are turned into the highest step
 * at or below them. Power applies them itself, records the stock state first and restores it afterwards.
 */
object RootPowerBridge {
    data class Caps(val gpuCapMhz: Int = 0, val cpuCapPercent: Int = 0, val primeCapPercent: Int = 0) {
        val none: Boolean get() = gpuCapMhz <= 0 && cpuCapPercent <= 0 && primeCapPercent <= 0
    }

    private val trialBackup = HashMap<String, String?>()

    /** The caps a stored Power setting amounts to; zeros when Power is off or in Auto for that game. */
    fun caps(context: Context, scope: String?): Caps {
        val config = PowerStore.load(context, scope)
        if (!config.enabled || config.mode != PowerMode.CUSTOM) return Caps()
        val hw = runCatching { HardwareProbe.read() }.getOrNull() ?: return Caps()
        val gpu = config.gpuMax?.let { i -> hw.gpu?.stepsHz?.getOrNull(i)?.let { (it / 1_000_000).toInt() } } ?: 0
        val gpuCap = if (hw.gpu != null && config.gpuMax == hw.gpu.top) 0 else gpu
        fun share(i: Int): Int {
            val c = hw.clusters.getOrNull(i) ?: return 0
            val idx = config.clusterMax.getOrNull(i) ?: return 0
            if (idx >= c.top) return 0
            return (c.stepsKhz[idx.coerceIn(0, c.top)] * 100L / c.highest).toInt()
        }
        val cpu = share(0)
        val prime = if (hw.clusters.size > 1) share(hw.clusters.lastIndex) else 0
        val primeOwn = if (prime > 0 && (cpu == 0 || prime < cpu)) prime else 0
        return Caps(nearest(gpuCap, RootPerfProfile.GPU_CAPS), nearest(cpu, RootPerfProfile.CPU_CAPS),
            nearest(primeOwn, RootPerfProfile.PRIME_CAPS))
    }

    /** Saves the caps as the game's own Power setting (scope) or the shared one (null), and lets Power pick it up. */
    fun setCaps(context: Context, scope: String?, caps: Caps): String {
        val base = PowerStore.load(context, scope)
        val next = if (caps.none) base.copy(enabled = false)
        else configFor(base, caps) ?: return "power: no frequency tables on this device"
        PowerStore.save(context, scope, next, perGame = scope != null)
        PowerManager.refresh(context)
        return if (caps.none) "power: off" else "power: custom " + describe(caps)
    }

    /** A trial changes the running game's Power setting and remembers the one it replaced until [endTrial]. */
    @Synchronized
    fun trial(context: Context, scope: String, caps: Caps): String {
        if (scope !in trialBackup) trialBackup[scope] = if (PowerStore.hasGameConfig(context, scope)) PowerStore.load(context, scope).encode() else null
        return setCaps(context, scope, caps)
    }

    @Synchronized
    fun endTrial(context: Context, scope: String?): String {
        val keys = if (scope != null && scope in trialBackup) listOf(scope) else trialBackup.keys.toList()
        keys.forEach { key ->
            val old = trialBackup.remove(key)
            val config = old?.let { PowerConfig.decode(it) }
            if (config != null) PowerStore.save(context, key, config, perGame = true) else PowerStore.forgetGame(context, key)
        }
        PowerManager.refresh(context)
        return if (keys.isEmpty()) "power: unchanged" else "power: setting before the trial restored"
    }

    /** The agent's old profile names: off, efficient (Auto, cool) and performance (Auto, max). */
    fun setProfile(context: Context, profile: String) {
        val base = PowerStore.load(context, null)
        val next = when (profile) {
            "efficient" -> base.copy(enabled = true, mode = PowerMode.AUTO, bias = com.droiddeck.launcher.power.Bias.COOL)
            "performance" -> base.copy(enabled = true, mode = PowerMode.AUTO, bias = com.droiddeck.launcher.power.Bias.MAX)
            else -> base.copy(enabled = false)
        }
        PowerStore.save(context, null, next, perGame = false)
        PowerManager.refresh(context)
    }

    fun profile(context: Context): String {
        val c = PowerStore.load(context, null)
        return when {
            !c.enabled -> "off"
            c.mode == PowerMode.AUTO && c.bias == com.droiddeck.launcher.power.Bias.MAX -> "performance"
            c.mode == PowerMode.AUTO -> "efficient"
            else -> "custom"
        }
    }

    /** Fan on = the vendor's sport curve while Power runs, off = the vendor's own setting. */
    fun setFan(context: Context, on: Boolean) {
        val base = PowerStore.load(context, null)
        PowerStore.save(context, null, base.copy(enabled = base.enabled || on, fan = if (on) FanMode.SPORT else FanMode.STOCK), perGame = false)
        PowerManager.refresh(context)
    }

    fun fan(context: Context): Boolean = PowerStore.load(context, null).let { it.enabled && it.fan != FanMode.STOCK }

    private fun configFor(base: PowerConfig, caps: Caps): PowerConfig? {
        val hw = runCatching { HardwareProbe.read() }.getOrNull()?.takeIf { it.supported } ?: return null
        val clusterMax = hw.clusters.mapIndexed { i, c ->
            val shares = listOfNotNull(caps.cpuCapPercent.takeIf { it > 0 },
                caps.primeCapPercent.takeIf { it > 0 && hw.clusters.size > 1 && i == hw.clusters.lastIndex })
            val share = shares.minOrNull() ?: return@mapIndexed c.top
            c.indexAtOrBelow((c.highest * share / 100L).toInt())
        }
        val gpuMax = hw.gpu?.let { g ->
            if (caps.gpuCapMhz <= 0) g.top
            else g.stepsHz.indexOfLast { it <= caps.gpuCapMhz * 1_000_000L }.coerceAtLeast(0)
        }
        return base.copy(enabled = true, mode = PowerMode.CUSTOM, budget = 100, clusterMax = clusterMax, gpuMax = gpuMax)
    }

    private fun describe(caps: Caps) = listOfNotNull(
        caps.gpuCapMhz.takeIf { it > 0 }?.let { "gpu <= $it MHz" },
        caps.cpuCapPercent.takeIf { it > 0 }?.let { "cpu <= $it %" },
        caps.primeCapPercent.takeIf { it > 0 }?.let { "prime <= $it %" },
    ).joinToString(", ")

    private fun nearest(value: Int, allowed: List<Int>): Int =
        if (value <= 0) 0 else allowed.filter { it > 0 }.minByOrNull { kotlin.math.abs(it - value) } ?: 0
}
