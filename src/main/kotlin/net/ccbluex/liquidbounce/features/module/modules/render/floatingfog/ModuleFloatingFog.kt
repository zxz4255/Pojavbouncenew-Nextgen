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
package net.ccbluex.liquidbounce.features.module.modules.render.floatingfog

import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * 100% faithful port of NeoRaven's `FloatingFogModule` (`Floating Fog` / `漂浮雾气`).
 *
 * Half-resolution 20-step volumetric raymarched drifting mist (`onyx_floating_fog.fsh`) +
 * 4-tap bilateral depth-aware edge-preserving upsample (`onyx_floating_fog_composite.fsh`) +
 * SplitMix64 depth-tested 3D world motes (`onyx_floating_fog_mote.vsh/.fsh`).
 */
object ModuleFloatingFog : ClientModule(
    name = "FloatingFog",
    category = ModuleCategories.RENDER,
    aliases = listOf("Floating Fog", "VolumetricFog", "NeoRavenFloatingFog", "漂浮雾气"),
) {

    // Exact defaults from NeoRaven's `modules.json` (-8217427 = 0xFF829EAD, 58%, 56 m, 100%, true)
    val color by color("Color", Color4b(0x82, 0x9E, 0xAD, 0xFF))
    val fogDensity by int("FogDensity", 58, 0..100, "%")
    val fogRange by float("FogRange", 56.0f, 16.0f..96.0f, "m")
    val driftSpeed by int("DriftSpeed", 100, 0..200, "%")
    val floatingParticles by boolean("FloatingParticles", true)

    override val tag: String
        get() = "${fogDensity}%"

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        FloatingFogRenderer.closeResources()
    }

    override fun onEnabled() {
        FloatingFogRenderer.reset()
    }

    override fun onDisabled() {
        FloatingFogRenderer.closeResources()
    }

}
