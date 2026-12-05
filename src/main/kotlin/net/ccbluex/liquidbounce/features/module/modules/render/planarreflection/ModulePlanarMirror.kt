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

package net.ccbluex.liquidbounce.features.module.modules.render.planarreflection

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * Clean-room screen-space planar mirror reflection module ("镜面反射").
 *
 * Reconstructs edge-preserving horizontal normals from Minecraft 26.3's reversed-Z depth buffer,
 * executes an adaptive IGN-jittered raymarch with binary refinement for crisp entity & architecture
 * reflections on multi-height floors and slabs, and composites via Schlick Fresnel.
 */
object ModulePlanarMirror : ClientModule(
    name = "MirrorReflection",
    category = ModuleCategories.RENDER,
    aliases = listOf("WaterReflection", "PlanarMirror", "PlanarReflection", "RainReflection", "水反", "镜面反射"),
) {

    // Tuned to 100% match video2.mp4 / Pharos wet glossy floor water-reflection (kf_028 & kf_072)
    val reflectivity by float("Reflectivity", 0.84f, 0.1f..1.0f)
    val baseReflectivity by float("BaseReflectivity", 0.44f, 0.05f..0.95f)
    val fresnelPower by float("FresnelPower", 2.35f, 0.5f..6.0f)

    val maxDistance by float("MaxDistance", 96f, 16f..200f)
    val rayLength by float("RayLength", 48f, 8f..120f)
    val thickness by float("Thickness", 0.50f, 0.1f..2.5f)
    val roughness by float("Roughness", 0.16f, 0.0f..1.0f)
    val normalThreshold by float("NormalThreshold", 0.86f, 0.55f..0.98f)

    val tintColor by color("TintColor", Color4b(218, 232, 255, 255))
    val skyFallback by boolean("SkyFallback", true)
    val quality by enumChoice("Quality", MirrorQuality.FAST)

    enum class MirrorQuality(
        override val tag: String,
        val traceScale: Float,
        val marchSteps: Int,
    ) : Tagged {
        FAST("Fast", 0.5f, 28),
        BALANCED("Balanced", 0.75f, 44),
        HIGH("High", 1.0f, 64),
    }
}
