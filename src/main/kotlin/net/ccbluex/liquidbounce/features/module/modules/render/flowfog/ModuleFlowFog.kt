package net.ccbluex.liquidbounce.features.module.modules.render.flowfog

import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/** Analytical, untextured drifting banks. Independent of FloatingFog and vanilla fog. */
object ModuleFlowFog : ClientModule(
    name = "FlowFog", category = ModuleCategories.RENDER,
    aliases = listOf("FlowingMist", "DriftFog", "流动迷雾"),
) {
    val density by float("Density", 0.68f, 0f..2.5f)
    val tint by color("Color", Color4b(175, 195, 215, 255))
    val radius by float("Radius", 20f, 5f..20f, "m")
    val banks by int("Banks", 22, 4..32)
    val size by float("Size", 1f, 0.4f..1.65f)
    val speed by float("DriftSpeed", 0.85f, 0f..3f, "m/s")
    val gust by float("Turbulence", 0.72f, 0f..1.5f)
    val wind by float("WindAngle", 24f, -180f..180f, "°")
    val spread by float("VerticalSpread", 5.4f, 1.5f..18f, "m")
    val seed by int("Seed", 763, 1..65535).onChanged { FlowFogRenderer.reset() }

    @Suppress("unused")
    private val resetWorld = handler<WorldChangeEvent> { FlowFogRenderer.reset() }
    @Suppress("unused")
    private val clipOnChange = handler<BlockChangeEvent> { FlowFogRenderer.blockChanged() }
    override fun onEnabled() = FlowFogRenderer.reset()
    override fun onDisabled() = FlowFogRenderer.reset()
}
