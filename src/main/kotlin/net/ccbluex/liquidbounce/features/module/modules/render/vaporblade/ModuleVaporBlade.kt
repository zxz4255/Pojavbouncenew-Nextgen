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

package net.ccbluex.liquidbounce.features.module.modules.render.vaporblade

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.item.isAxe
import net.ccbluex.liquidbounce.utils.item.isSword

/**
 * Held-item water-vapor sword aura module ("水汽剑").
 *
 * Renders billowing upward-rising vapor plumes, glowing crystalline silhouette rim,
 * flowing inner frost caustic veins, and motion-advected swing vapor arcs around held items.
 * Defaults to luminous ice-blue and frost-white, fully color-configurable.
 */
object ModuleVaporBlade : ClientModule("VaporBlade", ModuleCategories.RENDER) {

    val primaryColor by color("PrimaryColor", Color4b(92, 188, 255, 255))
    val coreColor by color("CoreColor", Color4b(242, 250, 255, 255))

    val vaporDensity by float("VaporDensity", 1.15f, 0.2f..2.5f)
    val vaporHeight by float("VaporHeight", 1.15f, 0.3f..2.5f)
    val flowSpeed by float("FlowSpeed", 1.15f, 0.2f..3.0f)
    val rimGlow by float("RimGlow", 1.10f, 0.0f..2.5f)
    val frostVeins by float("FrostVeins", 1.05f, 0.0f..2.5f)

    val swingTrail by boolean("SwingTrail", true)
    val trailPersistence by float("TrailPersistence", 0.84f, 0.45f..0.95f)
    val onlyWeapons by boolean("OnlyWeapons", false)

    val quality by enumChoice("Quality", VaporQuality.BALANCED)

    enum class VaporQuality(override val tag: String, val shaderLevel: Int, val trailScale: Float) : Tagged {
        FAST("Fast", 0, 0.35f),
        BALANCED("Balanced", 1, 0.5f),
        HIGH("High", 2, 0.65f),
    }

    fun shouldApplyToHeldItems(): Boolean {
        if (!running) {
            return false
        }
        val localPlayer = mc.player ?: return false
        if (!onlyWeapons) {
            return !localPlayer.mainHandItem.isEmpty || !localPlayer.offhandItem.isEmpty
        }
        val main = localPlayer.mainHandItem
        val off = localPlayer.offhandItem
        return main.isSword || main.isAxe || off.isSword || off.isAxe
    }

    override fun onDisabled() {
        VaporBladeRenderer.resetTrail()
    }
}
