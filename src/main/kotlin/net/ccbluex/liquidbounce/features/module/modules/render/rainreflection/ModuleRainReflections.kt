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

package net.ccbluex.liquidbounce.features.module.modules.render.rainreflection

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories

/** Directional mirrors on visible wet surfaces. No near-player fill or image stretching. */
object ModuleRainReflections : ClientModule(
    name = "RainReflections", category = ModuleCategories.RENDER,
    aliases = listOf("RainReflection", "WaterReflection", "雨天反射", "水反"),
) {
    enum class SurfaceMode(override val tag: String) : Tagged {
        BOTH("Both"), WATER("Water"), GROUND("Ground"), GROUND_REFLECT("GroundReflect")
    }

    val surface by enumChoice("Surface", SurfaceMode.BOTH)
    val onlyWhileRaining by boolean("OnlyWhileRaining", true)
    val allFaces by boolean("AllFaces", true)
    val skyExposedOnly by boolean("SkyExposedOnly", false).onChanged { RainReflectionRenderer.invalidateCache() }
    val checkBiome by boolean("CheckBiome", false).onChanged { RainReflectionRenderer.invalidateCache() }
    val reflectEntities by boolean("ReflectEntities", true)
    val reflectLyrics by boolean("ReflectLyrics", true)
    val strength by float("Strength", 1f, 0f..2.5f)
    val ground by float("WetGround", .32f, 0f..1f)
    val water by float("WaterMirror", .55f, 0f..1f)
    val grazing by float("Grazing", .24f, 0f..1f)
    val softness by float("Softness", .86f, 0f..3f, "px")
    val cool by float("CoolTint", .17f, 0f..1f)
    val traceLength by int("TraceLength", 48, 12..96, "m")
    val updateBudget by int("SectionBudget", 12, 4..48)
    // Optional small world-anchored ripples. Zero by default: the unperturbed normal is exact.
    val ripples by boolean("Ripples", false)
    val waveStrength by float("WaveStrength", .18f, 0f..1f).visibleWhen { ripples }

    @Suppress("unused")
    private val worldChanged = handler<WorldChangeEvent> { RainReflectionRenderer.invalidateCache() }
    @Suppress("unused")
    private val blockChanged = handler<BlockChangeEvent> { RainReflectionRenderer.dirty(it.blockPos) }
    override fun onEnabled() = RainReflectionRenderer.invalidateCache()
    override fun onDisabled() = RainReflectionRenderer.invalidateCache()
}
