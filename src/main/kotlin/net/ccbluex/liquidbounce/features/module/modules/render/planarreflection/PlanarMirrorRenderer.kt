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

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.buffers.CachedUniform
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.setPipeline
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.util.Util
import org.joml.Matrix4f
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Clean-room two-pass screen-space planar mirror reflection renderer for [ModulePlanarMirror].
 */
object PlanarMirrorRenderer : MinecraftShortcuts {

    private const val LABEL = "${LiquidBounce.CLIENT_NAME} PlanarMirror"

    private val sceneCopyTarget = LazyRenderTargetHolder("$LABEL SceneCopy", useDepth = true)
    private val traceTarget = LazyRenderTargetHolder("$LABEL Trace", useDepth = false)

    private val linearSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
    private val nearestSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)

    private val viewProjScratch = Matrix4f()
    private val invViewProjScratch = Matrix4f()

    private data class MirrorUniform(
        val invViewProj: Matrix4f,
        val viewProj: Matrix4f,
        val camX: Float,
        val camY: Float,
        val camZ: Float,
        val time: Float,
        val reflectivity: Float,
        val fresnelPower: Float,
        val baseReflectivity: Float,
        val maxDistance: Float,
        val rayLength: Float,
        val marchSteps: Float,
        val thickness: Float,
        val roughness: Float,
        val tintR: Float,
        val tintG: Float,
        val tintB: Float,
        val skyFallback: Float,
        val horizonR: Float,
        val horizonG: Float,
        val horizonB: Float,
        val zZeroToOne: Float,
        val zenithR: Float,
        val zenithG: Float,
        val zenithB: Float,
        val normalThreshold: Float,
        val invFullW: Float,
        val invFullH: Float,
        val invTraceW: Float,
        val invTraceH: Float,
    )

    private val uniformBuffer = CachedUniform<MirrorUniform>(ClientUniformDefine.PLANAR_MIRROR) { u ->
        putMat4f(u.invViewProj)
        putMat4f(u.viewProj)
        putVec4(u.camX, u.camY, u.camZ, u.time)
        putVec4(u.reflectivity, u.fresnelPower, u.baseReflectivity, u.maxDistance)
        putVec4(u.rayLength, u.marchSteps, u.thickness, u.roughness)
        putVec4(u.tintR, u.tintG, u.tintB, u.skyFallback)
        putVec4(u.horizonR, u.horizonG, u.horizonB, u.zZeroToOne)
        putVec4(u.zenithR, u.zenithG, u.zenithB, u.normalThreshold)
        putVec4(u.invFullW, u.invFullH, u.invTraceW, u.invTraceH)
    }

    @JvmStatic
    fun render(cameraState: CameraRenderState, mainTarget: RenderTarget) {
        if (!ModulePlanarMirror.running) {
            return
        }
        val level = mc.level ?: return
        val fullW = mainTarget.width
        val fullH = mainTarget.height
        if (fullW <= 0 || fullH <= 0 || !mainTarget.hasDepth()) {
            return
        }

        // Copy scene color & reversed-Z depth so trace and composite sample cleanly without feedback loops
        val sceneCopy = sceneCopyTarget.initAndGet(fullW, fullH)
        sceneCopy.copyColorFrom(mainTarget)
        sceneCopy.copyDepthFrom(mainTarget)
        val sceneColorView = sceneCopy.colorTextureView ?: return
        val sceneDepthView = sceneCopy.depthTextureView ?: return

        val quality = ModulePlanarMirror.quality
        val traceW = max((fullW * quality.traceScale).toInt(), 64)
        val traceH = max((fullH * quality.traceScale).toInt(), 64)
        val trace = traceTarget.initAndGet(traceW, traceH)
        val traceView = trace.colorTextureView ?: return

        viewProjScratch.set(cameraState.projectionMatrix).mul(cameraState.viewRotationMatrix)
        invViewProjScratch.set(viewProjScratch).invert()

        val dayFraction = (level.defaultClockTime % 24000L).toFloat() / 24000f
        val sunElevation = sin(dayFraction * 2.0 * PI).toFloat()
        val dayFactor = ((sunElevation + 0.15f) / 0.85f).coerceIn(0f, 1f)

        // Smooth day/night sky fallback palette
        val horizonR = 0.08f + 0.66f * dayFactor
        val horizonG = 0.11f + 0.72f * dayFactor
        val horizonB = 0.18f + 0.77f * dayFactor
        val zenithR = 0.04f + 0.42f * dayFactor
        val zenithG = 0.06f + 0.60f * dayFactor
        val zenithB = 0.14f + 0.82f * dayFactor

        val camPos = cameraState.pos
        val tint = ModulePlanarMirror.tintColor
        val zZeroToOne = if (RenderSystem.getDevice().deviceInfo.isZZeroToOne()) 1f else 0f

        val slice = uniformBuffer.get(
            MirrorUniform(
                invViewProj = Matrix4f(invViewProjScratch),
                viewProj = Matrix4f(viewProjScratch),
                camX = camPos.x.toFloat(),
                camY = camPos.y.toFloat(),
                camZ = camPos.z.toFloat(),
                time = (Util.getMillis() % 10_000_000L) * 0.001f,
                reflectivity = ModulePlanarMirror.reflectivity,
                fresnelPower = ModulePlanarMirror.fresnelPower,
                baseReflectivity = ModulePlanarMirror.baseReflectivity,
                maxDistance = ModulePlanarMirror.maxDistance,
                rayLength = ModulePlanarMirror.rayLength,
                marchSteps = quality.marchSteps.toFloat(),
                thickness = ModulePlanarMirror.thickness,
                roughness = ModulePlanarMirror.roughness,
                tintR = tint.r / 255f,
                tintG = tint.g / 255f,
                tintB = tint.b / 255f,
                skyFallback = if (ModulePlanarMirror.skyFallback) 1f else 0f,
                horizonR = horizonR,
                horizonG = horizonG,
                horizonB = horizonB,
                zZeroToOne = zZeroToOne,
                zenithR = zenithR,
                zenithG = zenithG,
                zenithB = zenithB,
                normalThreshold = ModulePlanarMirror.normalThreshold,
                invFullW = 1f / fullW,
                invFullH = 1f / fullH,
                invTraceW = 1f / traceW,
                invTraceH = 1f / traceH,
            )
        )

        // Pass 1: Screen-space planar reflection raymarch + binary refinement
        trace.createRenderPass({ "$LABEL trace" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.PlanarMirror.Trace)
            pass.setUniform("SceneColor", sceneColorView, linearSampler)
            pass.setUniform("SceneDepth", sceneDepthView, nearestSampler)
            pass.setUniform(ClientUniformDefine.PLANAR_MIRROR.uboName, slice)
            pass.draw(3, 1, 0, 0)
        }

        // Pass 2: Full-resolution edge-locked Fresnel composite onto mainTarget
        mainTarget.createRenderPass({ "$LABEL composite" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.PlanarMirror.Composite)
            pass.setUniform("SceneColor", sceneColorView, linearSampler)
            pass.setUniform("SceneDepth", sceneDepthView, nearestSampler)
            pass.setUniform("ReflectionTex", traceView, linearSampler)
            pass.setUniform(ClientUniformDefine.PLANAR_MIRROR.uboName, slice)
            pass.draw(3, 1, 0, 0)
        }
    }

    @JvmStatic
    fun closeResources() {
        sceneCopyTarget.close()
        traceTarget.close()
        uniformBuffer.close()
    }
}
