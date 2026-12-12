/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.features.module.modules.render.astronaut

import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * Pixel-level reproduction of `video5.mp4`'s Astronaut dark global environment (`暗黑全局环境`):
 *   - Dark obsidian-slate block desaturation, darkening & silky texture smoothing across all blocks,
 *   - Depth-reconstructed 10-tap Screen-Space Ambient Occlusion (SSAO) in block corners & steps,
 *   - Wet block glaze, raindrop micro-ripples & dark planar floor reflections,
 *   - Overcast slate sky (`#35383F` zenith -> `#4A4D54` horizon mist) & exponential distance fog,
 *   - Slanted silver-grey rain streaks,
 *   - Depth-gated nearby entity preservation so players, armor & glint stay vivid.
 */
object ModuleAstronautEnv : ClientModule(
    name = "AstronautEnv",
    category = ModuleCategories.RENDER,
    aliases = listOf("DarkEnvironment", "Video5Env", "AstronautWorld", "暗黑全局环境", "暗黑环境"),
) {

    val blockDarkness by float("BlockDarkness", 78f, 0f..100f, "%")
    val blockDesaturation by float("BlockDesaturation", 90f, 0f..100f, "%")
    val blockSmoothness by float("BlockSmoothness", 30f, 0f..75f, "%")

    val ambientOcclusion by boolean("AmbientOcclusion", true)
    val aoStrength by float("AOStrength", 82f, 0f..150f, "%")
        .visibleWhen { ambientOcclusion }

    val wetBlocks by boolean("WetBlocks", true)
    val wetStrength by float("WetStrength", 85f, 0f..150f, "%")
        .visibleWhen { wetBlocks }
    val wetRipples by boolean("WetRipples", true)
        .visibleWhen { wetBlocks }

    val darkSky by boolean("DarkSky", true)
    val skyZenithColor by color("SkyZenithColor", Color4b(53, 56, 63, 255))
    val horizonFogColor by color("HorizonFogColor", Color4b(74, 77, 84, 255))

    val fogStart by float("FogStart", 6.0f, 0.0f..48.0f, "m")
    val fogEnd by float("FogEnd", 44.0f, 12.0f..128.0f, "m")

    val rainStreaks by boolean("RainStreaks", true)
    val rainDensity by float("RainDensity", 75f, 0f..150f, "%")
        .visibleWhen { rainStreaks }

    val preserveEntities by boolean("PreserveEntities", true)

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        AstronautEnvRenderer.reset()
    }

    override fun onEnabled() {
        AstronautEnvRenderer.reset()
    }

    override fun onDisabled() {
        AstronautEnvRenderer.closeResources()
    }

}
