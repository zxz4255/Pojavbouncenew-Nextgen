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

package net.ccbluex.liquidbounce.render.engine

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import net.ccbluex.liquidbounce.features.module.modules.render.esp.modes.EspGlowMode
import net.ccbluex.liquidbounce.features.module.modules.render.pharos.ModulePharosHud
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.renderer.MappableRingBuffer
import java.util.function.Supplier

/**
 * Captures vanilla's filled entity silhouette target right before edge-extraction and renders
 * the video2.mp4 / Pharos luminous lavender-white Player ESP (translucent holographic fill +
 * razor-sharp pure white contour + silky outer bloom halo) in a single fast shader pass.
 */
object EspPharosRenderer {

    private val nearestSampler by lazy(LazyThreadSafetyMode.NONE) {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
    }
    private val maskTarget = LazyRenderTargetHolder("EspPharos Mask", useDepth = false)
    private var uniformRing: MappableRingBuffer? = null
    private var maskReady = false

    private fun ensureRing(): MappableRingBuffer {
        var r = uniformRing
        if (r == null) {
            r = ClientUniformDefine.ESP_PHAROS_GLOW.createRingBuffer(Supplier { "EspPharos UBO" })
            uniformRing = r
        }
        return r
    }

    @JvmStatic
    fun invalidateMask() {
        maskReady = false
    }

    private fun isPharosGlowActive(): Boolean =
        (EspGlowMode.running && EspGlowMode.pharosGlow) || ModulePharosHud.isPlayerEspActive()

    @JvmStatic
    fun captureMask(outline: RenderTarget, frameHasOutline: Boolean) {
        maskReady = false
        if (!isPharosGlowActive() || !frameHasOutline ||
            outline.width <= 0 || outline.height <= 0 || outline.colorTexture == null
        ) {
            return
        }
        val mask = maskTarget.initAndGet(outline.width, outline.height)
        mask.copyColorFrom(outline)
        maskReady = true
    }

    @JvmStatic
    fun render(target: RenderTarget) {
        if (!maskReady || !isPharosGlowActive()) {
            maskReady = false
            return
        }
        maskReady = false
        val maskView = maskTarget.get()?.colorTextureView ?: return

        val ring = ensureRing()
        ring.rotate()
        val slice = ring.currentBuffer().slice()
        val useStandalone = EspGlowMode.running && EspGlowMode.pharosGlow
        val fillAlpha = if (useStandalone) EspGlowMode.fillAlpha else ModulePharosHud.playerEspFillAlpha()
        val outlineWidth = if (useStandalone) EspGlowMode.outlineWidth else ModulePharosHud.playerEspOutlineWidth()
        val bloomRadius = if (useStandalone) EspGlowMode.bloomRadius else ModulePharosHud.playerEspBloomRadius()
        val bloomStrength = if (useStandalone) EspGlowMode.bloomStrength else ModulePharosHud.playerEspBloomStrength()
        val rim = if (useStandalone) EspGlowMode.rimColor else ModulePharosHud.playerEspRimColor()
        slice.writeStd140 {
            putVec4(
                fillAlpha,
                outlineWidth,
                bloomRadius,
                bloomStrength,
            )
            putVec4(
                (rim.r and 0xFF) / 255f,
                (rim.g and 0xFF) / 255f,
                (rim.b and 0xFF) / 255f,
                (rim.a and 0xFF) / 255f,
            )
        }

        target.createRenderPass({ "EspPharos Glow" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.EspPharosGlow)
            pass.setUniform("outlineTex", maskView, nearestSampler)
            pass.setUniform(ClientUniformDefine.ESP_PHAROS_GLOW.uboName, slice)
            pass.draw(3, 1, 0, 0)
        }
    }

    @JvmStatic
    fun closeResources() {
        maskReady = false
        maskTarget.close()
        uniformRing?.close()
        uniformRing = null
    }
}
