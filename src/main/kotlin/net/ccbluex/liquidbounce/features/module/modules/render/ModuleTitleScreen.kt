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

package net.ccbluex.liquidbounce.features.module.modules.render

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * Controls the 100% natively rendered LiquidBounce Title Screen & Multiplayer UI system.
 *
 * Supports:
 * - Authentic Web LiquidBounce Classic layout & animations
 * - Outward-tilted 3D Perspective Card mode with an embedded live interactive right-side Server Browser
 * - Original LiquidBounce Aurora shader background, Flux Blob & Flux Bubble shader backgrounds, or Vanilla panorama
 */
object ModuleTitleScreen : ClientModule("TitleScreen", ModuleCategories.RENDER, state = true) {

    var layoutStyle by enumChoice("LayoutStyle", LayoutStyle.CLASSIC)
    var backgroundStyle by enumChoice("BackgroundStyle", BackgroundStyle.AURORA)
    val accentColor by color("AccentColor", Color4b(70, 119, 255, 255))

    val cardTiltAngle by float("CardTiltAngle", 10f, 0f..24f)
    val cardExtrusion by float("CardExtrusion", 9f, 2f..20f)
    val cardPerspective by float("CardPerspective", 1350f, 750f..2200f)
    val cardHoverPop by float("CardHoverPop", 26f, 6f..60f)
    val cardMouseParallax by float("CardMouseParallax", 0.75f, 0.0f..2.0f)

    val replaceMultiplayer by boolean("ReplaceMultiplayer", true)

    /** Temporary runtime flag toggled by the "Basic Mode" button on the Title Screen. */
    @Volatile
    var basicModeOverride: Boolean = false

    /**
     * Note: [ClientModule.running] requires being in-game; the Title Screen runs outside a world,
     * so we check [enabled] and [SelfDestruct.isDestructed] directly.
     */
    val active: Boolean
        get() = enabled && !SelfDestruct.isDestructed && !basicModeOverride

    fun cycleBackground(): BackgroundStyle {
        val entries = BackgroundStyle.entries
        val next = entries[(backgroundStyle.ordinal + 1) % entries.size]
        backgroundStyle = next
        return next
    }

    fun toggleLayoutStyle(): LayoutStyle {
        val next = if (layoutStyle == LayoutStyle.CLASSIC) LayoutStyle.CARDS_3D else LayoutStyle.CLASSIC
        layoutStyle = next
        return next
    }

    override fun onEnabled() {
        basicModeOverride = false
    }

    enum class LayoutStyle(override val tag: String) : Tagged {
        CLASSIC("Classic"),
        CARDS_3D("3DCards"),
    }

    enum class BackgroundStyle(override val tag: String, val label: String) : Tagged {
        AURORA("Aurora", "LB Aurora"),
        FLUX_BLOB("FluxBlob", "Flux Blob"),
        FLUX_BUBBLE("FluxBubble", "Flux Bubble"),
        VANILLA("Vanilla", "Vanilla"),
    }
}
