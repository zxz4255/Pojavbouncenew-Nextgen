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

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTextureView
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.render.clearColorAndDepth
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.util.Util
import org.joml.Vector4f
import java.util.Optional
import java.util.OptionalDouble
import java.util.function.Supplier
import kotlin.math.max

/**
 * Optimized offscreen capture + half-res advected water-vapor simulation + early-out shader composite
 * renderer for [ModuleVaporBlade] ("水汽剑").
 *
 * Uses dedicated triple-buffered UBO rings per pass, explicitly clears newly allocated trail targets
 * to prevent uninitialized VRAM tile artifacts, and simulates continuous smooth rising vapor instead
 * of blocky discrete silhouette copies.
 */
object VaporBladeRenderer : MinecraftShortcuts {

    private const val LABEL = "${LiquidBounce.CLIENT_NAME} VaporBlade"

    private val captureTarget = LazyRenderTargetHolder("$LABEL Capture", useDepth = true)
    private val trailTargets = arrayOf(
        LazyRenderTargetHolder("$LABEL Trail 0", useDepth = false),
        LazyRenderTargetHolder("$LABEL Trail 1", useDepth = false),
    )

    private var trailRing: MappableRingBuffer? = null
    private var compositeRing: MappableRingBuffer? = null

    private val linearSampler by lazy(LazyThreadSafetyMode.NONE) {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
    }
    private val nearestSampler by lazy(LazyThreadSafetyMode.NONE) {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
    }

    private var captured = false
    private var trailIndex = 0
    private var trailInitialized = false
    private var lastTrailW = 0
    private var lastTrailH = 0

    private var lastTimeSec = 0.0
    private var lastYaw = 0f
    private var lastPitch = 0f
    private var hasLastAngles = false
    private var smoothedSwingBoost = 0f

    private fun ensureRings() {
        if (trailRing == null) {
            trailRing = ClientUniformDefine.VAPOR_BLADE.createRingBuffer(Supplier { "$LABEL Trail UBO" })
        }
        if (compositeRing == null) {
            compositeRing = ClientUniformDefine.VAPOR_BLADE.createRingBuffer(Supplier { "$LABEL Composite UBO" })
        }
    }

    private fun writeVaporUbo(
        ring: MappableRingBuffer,
        primaryR: Float,
        primaryG: Float,
        primaryB: Float,
        vaporDensity: Float,
        coreR: Float,
        coreG: Float,
        coreB: Float,
        rimGlow: Float,
        time: Float,
        dt: Float,
        flowSpeed: Float,
        vaporHeight: Float,
        camDeltaYaw: Float,
        camDeltaPitch: Float,
        swingBoost: Float,
        trailPersistence: Float,
        frostVeins: Float,
        qualityLevel: Float,
        invResX: Float,
        invResY: Float,
    ): GpuBufferSlice {
        ring.rotate()
        val slice = ring.currentBuffer().slice()
        slice.writeStd140 {
            putVec4(primaryR, primaryG, primaryB, vaporDensity)
            putVec4(coreR, coreG, coreB, rimGlow)
            putVec4(time, dt, flowSpeed, vaporHeight)
            putVec4(camDeltaYaw, camDeltaPitch, swingBoost, trailPersistence)
            putVec4(frostVeins, qualityLevel, invResX, invResY)
        }
        return slice
    }

    @JvmStatic
    fun capture(frame: FeatureRenderDispatcher.PreparedFrame) {
        if (frame.isEmpty || !ModuleVaporBlade.shouldApplyToHeldItems()) {
            captured = false
            return
        }

        captureTarget.initAndGet().createRenderPass(
            { "$LABEL capture" },
            clearColor = Optional.of(Vector4f(0f, 0f, 0f, 0f)),
            clearDepth = OptionalDouble.of(0.0),
        ).use { pass ->
            RenderSystem.bindDefaultUniforms(pass)
            FeatureRenderDispatcher.renderAllFeatures(pass, frame)
        }

        captured = true
    }

    @JvmStatic
    fun compositeIfNeeded(target: RenderTarget) {
        if (!captured) {
            return
        }
        captured = false

        if (!ModuleVaporBlade.shouldApplyToHeldItems()) {
            return
        }

        val capture = captureTarget.get() ?: return
        val captureColor = capture.colorTextureView ?: return
        val captureDepth = capture.depthTextureView ?: return

        ensureRings()
        val tRing = trailRing ?: return
        val cRing = compositeRing ?: return

        val nowSec = (Util.getMillis() % 10_000_000L) * 0.001
        val dt = if (lastTimeSec > 0.0) {
            (nowSec - lastTimeSec).toFloat().coerceIn(0.001f, 0.05f)
        } else {
            1f / 60f
        }
        lastTimeSec = nowSec

        val localPlayer = mc.player
        var deltaYaw = 0f
        var deltaPitch = 0f
        if (localPlayer != null) {
            val yaw = localPlayer.yRot
            val pitch = localPlayer.xRot
            if (hasLastAngles) {
                deltaYaw = wrapDeltaDegrees(yaw - lastYaw).coerceIn(-18f, 18f)
                deltaPitch = (pitch - lastPitch).coerceIn(-18f, 18f)
            }
            lastYaw = yaw
            lastPitch = pitch
            hasLastAngles = true

            val swingTarget = if (localPlayer.isSwinging) 1.0f else 0.0f
            val blendRate = (dt * if (swingTarget > smoothedSwingBoost) 18f else 6f).coerceIn(0f, 1f)
            smoothedSwingBoost += (swingTarget - smoothedSwingBoost) * blendRate
        } else {
            hasLastAngles = false
            smoothedSwingBoost = 0f
        }

        val quality = ModuleVaporBlade.quality
        val fullW = max(target.width, 1)
        val fullH = max(target.height, 1)
        val primary = ModuleVaporBlade.primaryColor
        val core = ModuleVaporBlade.coreColor
        val pR = (primary.r and 0xFF) / 255f
        val pG = (primary.g and 0xFF) / 255f
        val pB = (primary.b and 0xFF) / 255f
        val cR = (core.r and 0xFF) / 255f
        val cG = (core.g and 0xFF) / 255f
        val cB = (core.b and 0xFF) / 255f

        // Always update the low-res smooth continuous vapor/halo field (even if swingTrail is off, use fast decay)
        val trailW = max((fullW * quality.trailScale).toInt(), 96)
        val trailH = max((fullH * quality.trailScale).toInt(), 96)
        val effPersistence = if (ModuleVaporBlade.swingTrail) {
            ModuleVaporBlade.trailPersistence
        } else {
            0.64f
        }

        val trailSlice = writeVaporUbo(
            ring = tRing,
            primaryR = pR, primaryG = pG, primaryB = pB,
            vaporDensity = ModuleVaporBlade.vaporDensity,
            coreR = cR, coreG = cG, coreB = cB,
            rimGlow = ModuleVaporBlade.rimGlow,
            time = nowSec.toFloat(),
            dt = dt,
            flowSpeed = ModuleVaporBlade.flowSpeed,
            vaporHeight = ModuleVaporBlade.vaporHeight,
            camDeltaYaw = deltaYaw,
            camDeltaPitch = deltaPitch,
            swingBoost = smoothedSwingBoost,
            trailPersistence = effPersistence,
            frostVeins = ModuleVaporBlade.frostVeins,
            qualityLevel = quality.shaderLevel.toFloat(),
            invResX = 1f / trailW,
            invResY = 1f / trailH,
        )
        val trailView = updateTrailPass(trailW, trailH, captureColor, captureDepth, trailSlice) ?: return

        val compositeSlice = writeVaporUbo(
            ring = cRing,
            primaryR = pR, primaryG = pG, primaryB = pB,
            vaporDensity = ModuleVaporBlade.vaporDensity,
            coreR = cR, coreG = cG, coreB = cB,
            rimGlow = ModuleVaporBlade.rimGlow,
            time = nowSec.toFloat(),
            dt = dt,
            flowSpeed = ModuleVaporBlade.flowSpeed,
            vaporHeight = ModuleVaporBlade.vaporHeight,
            camDeltaYaw = deltaYaw,
            camDeltaPitch = deltaPitch,
            swingBoost = smoothedSwingBoost,
            trailPersistence = effPersistence,
            frostVeins = ModuleVaporBlade.frostVeins,
            qualityLevel = quality.shaderLevel.toFloat(),
            invResX = 1f / fullW,
            invResY = 1f / fullH,
        )

        target.createRenderPass({ "$LABEL composite" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.VaporBlade.Composite)
            pass.setUniform("CaptureColor", captureColor, linearSampler)
            pass.setUniform("CaptureDepth", captureDepth, nearestSampler)
            pass.setUniform("TrailTex", trailView, linearSampler)
            pass.setUniform(ClientUniformDefine.VAPOR_BLADE.uboName, compositeSlice)
            pass.draw(3, 1, 0, 0)
        }
    }

    private fun updateTrailPass(
        trailW: Int,
        trailH: Int,
        captureColor: GpuTextureView,
        captureDepth: GpuTextureView,
        slice: GpuBufferSlice,
    ): GpuTextureView? {
        if (!trailInitialized || trailW != lastTrailW || trailH != lastTrailH) {
            val rt0 = trailTargets[0].initAndGet(trailW, trailH)
            val rt1 = trailTargets[1].initAndGet(trailW, trailH)
            // Explicitly clear newly allocated/resized targets to prevent uninitialized VRAM tile blocks!
            rt0.clearColorAndDepth()
            rt1.clearColorAndDepth()
            trailInitialized = true
            lastTrailW = trailW
            lastTrailH = trailH
            trailIndex = 0
        }

        val readIdx = trailIndex
        val writeIdx = 1 - trailIndex
        val prevView = trailTargets[readIdx].get()?.colorTextureView ?: return null
        val writeTarget = trailTargets[writeIdx].initAndGet(trailW, trailH)

        writeTarget.createRenderPass({ "$LABEL trail" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.VaporBlade.Trail)
            pass.setUniform("CaptureColor", captureColor, linearSampler)
            pass.setUniform("CaptureDepth", captureDepth, nearestSampler)
            pass.setUniform("PrevTrail", prevView, linearSampler)
            pass.setUniform(ClientUniformDefine.VAPOR_BLADE.uboName, slice)
            pass.draw(3, 1, 0, 0)
        }

        trailIndex = writeIdx
        return writeTarget.colorTextureView
    }

    private fun wrapDeltaDegrees(delta: Float): Float {
        var d = delta % 360f
        if (d >= 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    fun resetTrail() {
        captured = false
        trailInitialized = false
        hasLastAngles = false
        smoothedSwingBoost = 0f
    }

    @JvmStatic
    fun closeResources() {
        resetTrail()
        captureTarget.close()
        trailTargets[0].close()
        trailTargets[1].close()
        trailRing?.close(); trailRing = null
        compositeRing?.close(); compositeRing = null
    }
}
