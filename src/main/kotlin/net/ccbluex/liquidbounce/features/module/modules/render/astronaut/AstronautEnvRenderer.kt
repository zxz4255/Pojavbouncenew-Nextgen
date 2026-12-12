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

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.world.entity.LivingEntity
import org.joml.Matrix4f
import org.joml.Vector4f
import java.util.function.Supplier
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * GPU post-world renderer for [ModuleAstronautEnv].
 *
 * Runs immediately after `LevelRenderer.render` and before `WorldRenderEvent` so all world blocks,
 * terrain, and sky acquire the exact dark obsidian-slate wet overcast look of `video5.mp4`, while
 * custom 3D hit particles, shockwave rings, held items, and HUD remain 100% luminous.
 */
object AstronautEnvRenderer : MinecraftShortcuts {

    private const val LABEL = "${LiquidBounce.CLIENT_NAME} AstronautEnv"
    private const val KAWASE_OFFSET = 1.65f
    private const val MAX_MASK_ENTITIES = 4

    private val sceneCopyTarget = LazyRenderTargetHolder("$LABEL SceneCopy", useDepth = false)
    private val depthCopyTarget = LazyRenderTargetHolder("$LABEL DepthCopy", useDepth = true)
    private val halfBlurTarget = LazyRenderTargetHolder("$LABEL HalfBlur", useDepth = false)
    private val quarterBlurTarget = LazyRenderTargetHolder("$LABEL QuarterBlur", useDepth = false)
    private val upBlurTarget = LazyRenderTargetHolder("$LABEL UpBlur", useDepth = false)

    private var downHalfRing: MappableRingBuffer? = null
    private var downQuarterRing: MappableRingBuffer? = null
    private var upHalfRing: MappableRingBuffer? = null
    private var envRing: MappableRingBuffer? = null

    private var failed = false
    private val startNs = System.nanoTime()

    private val viewProjMat = Matrix4f()
    private val invViewProjMat = Matrix4f()
    private val clipTmp = Vector4f()

    private val entityRects = Array(MAX_MASK_ENTITIES) { FloatArray(4) }
    private val entityDepths = FloatArray(MAX_MASK_ENTITIES)
    private val candDistSq = DoubleArray(MAX_MASK_ENTITIES)
    private val candEntities = arrayOfNulls<LivingEntity>(MAX_MASK_ENTITIES)

    private val linearSampler by lazy(LazyThreadSafetyMode.NONE) {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
    }
    private val nearestSampler by lazy(LazyThreadSafetyMode.NONE) {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
    }

    fun reset() {
        failed = false
    }

    @JvmStatic
    fun closeResources() {
        sceneCopyTarget.close()
        depthCopyTarget.close()
        halfBlurTarget.close()
        quarterBlurTarget.close()
        upBlurTarget.close()
        downHalfRing?.close(); downHalfRing = null
        downQuarterRing?.close(); downQuarterRing = null
        upHalfRing?.close(); upHalfRing = null
        envRing?.close(); envRing = null
        failed = false
    }

    private fun ensureRings() {
        if (downHalfRing == null) {
            downHalfRing = ClientUniformDefine.ENVIRONMENT_FOG_BLUR.createRingBuffer(Supplier { "$LABEL DownHalf UBO" })
        }
        if (downQuarterRing == null) {
            downQuarterRing = ClientUniformDefine.ENVIRONMENT_FOG_BLUR.createRingBuffer(Supplier { "$LABEL DownQuarter UBO" })
        }
        if (upHalfRing == null) {
            upHalfRing = ClientUniformDefine.ENVIRONMENT_FOG_BLUR.createRingBuffer(Supplier { "$LABEL UpHalf UBO" })
        }
        if (envRing == null) {
            envRing = ClientUniformDefine.ASTRONAUT_ENV.createRingBuffer(Supplier { "$LABEL Env UBO" })
        }
    }

    @JvmStatic
    fun render(
        cameraState: CameraRenderState,
        projectionMatrix: Matrix4f,
        mainTarget: RenderTarget,
        partialTicks: Float,
    ) {
        if (failed || !ModuleAstronautEnv.running) return
        val level = mc.level ?: return
        if (mc.player == null) return

        val fullW = mainTarget.width
        val fullH = mainTarget.height
        if (fullW < 2 || fullH < 2 || !mainTarget.hasDepth()) return

        try {
            ensureRings()
            val dhRing = downHalfRing ?: return
            val dqRing = downQuarterRing ?: return
            val uhRing = upHalfRing ?: return
            val compRing = envRing ?: return

            viewProjMat.set(projectionMatrix).mul(cameraState.viewRotationMatrix)
            if (abs(viewProjMat.determinant()) < 1.0e-12f) return
            invViewProjMat.set(viewProjMat).invert()

            val sceneCopy = sceneCopyTarget.initAndGet(fullW, fullH)
            sceneCopy.copyColorFrom(mainTarget)
            val sceneView = sceneCopy.colorTextureView ?: return

            val depthCopy = depthCopyTarget.initAndGet(fullW, fullH)
            depthCopy.copyDepthFrom(mainTarget)
            val depthView = depthCopy.depthTextureView ?: return

            val hw = max(1, fullW / 2)
            val hh = max(1, fullH / 2)
            val qw = max(1, hw / 2)
            val qh = max(1, hh / 2)

            // Soft Dual-Kawase pyramid for wet block micro-smoothing & planar reflections
            val halfDown = halfBlurTarget.initAndGet(hw, hh)
            dhRing.rotate()
            val dhSlice = dhRing.currentBuffer().slice()
            dhSlice.writeStd140 { putVec4(fullW.toFloat(), fullH.toFloat(), KAWASE_OFFSET, 0.0f) }
            halfDown.createRenderPass({ "$LABEL Down Half" }, useDepthAttachment = false).use { pass ->
                pass.setPipeline(ClientRenderPipelines.EnvironmentFog.Down)
                pass.setUniform("Sampler0", sceneView, linearSampler)
                pass.setUniform(ClientUniformDefine.ENVIRONMENT_FOG_BLUR.uboName, dhSlice)
                pass.draw(3, 1, 0, 0)
            }
            val halfDownView = halfDown.colorTextureView ?: return

            val quarter = quarterBlurTarget.initAndGet(qw, qh)
            dqRing.rotate()
            val dqSlice = dqRing.currentBuffer().slice()
            dqSlice.writeStd140 { putVec4(hw.toFloat(), hh.toFloat(), KAWASE_OFFSET, 0.0f) }
            quarter.createRenderPass({ "$LABEL Down Quarter" }, useDepthAttachment = false).use { pass ->
                pass.setPipeline(ClientRenderPipelines.EnvironmentFog.Down)
                pass.setUniform("Sampler0", halfDownView, linearSampler)
                pass.setUniform(ClientUniformDefine.ENVIRONMENT_FOG_BLUR.uboName, dqSlice)
                pass.draw(3, 1, 0, 0)
            }
            val quarterView = quarter.colorTextureView ?: return

            val halfUp = upBlurTarget.initAndGet(hw, hh)
            uhRing.rotate()
            val uhSlice = uhRing.currentBuffer().slice()
            uhSlice.writeStd140 { putVec4(qw.toFloat(), qh.toFloat(), KAWASE_OFFSET, 0.0f) }
            halfUp.createRenderPass({ "$LABEL Up Half" }, useDepthAttachment = false).use { pass ->
                pass.setPipeline(ClientRenderPipelines.EnvironmentFog.Up)
                pass.setUniform("Sampler0", quarterView, linearSampler)
                pass.setUniform(ClientUniformDefine.ENVIRONMENT_FOG_BLUR.uboName, uhSlice)
                pass.draw(3, 1, 0, 0)
            }
            val blurView = halfUp.colorTextureView ?: return

            val camPos = cameraState.pos
            val entityCount = if (ModuleAstronautEnv.preserveEntities) {
                collectEntityDepthRects(level.entitiesForRendering(), camPos.x, camPos.y, camPos.z, partialTicks, cameraState.viewRotationMatrix)
            } else {
                0
            }

            val proj22 = projectionMatrix.m22()
            val proj32 = projectionMatrix.m32()
            val zeroToOne = abs(proj22) < 0.25f
            val clipZScale = if (zeroToOne) 1.0f else 2.0f
            val clipZBias = if (zeroToOne) 0.0f else -1.0f
            val reversedZ = if (proj32 > 0.0f) 1.0f else 0.0f

            val wrapX = (camPos.x - floor(camPos.x / 1024.0) * 1024.0).toFloat()
            val wrapY = camPos.y.toFloat()
            val wrapZ = (camPos.z - floor(camPos.z / 1024.0) * 1024.0).toFloat()
            val timeSec = ((System.nanoTime() - startNs) * 1.0e-9).toFloat()

            val zen = ModuleAstronautEnv.skyZenithColor
            val hor = ModuleAstronautEnv.horizonFogColor

            compRing.rotate()
            val compSlice = compRing.currentBuffer().slice()
            compSlice.writeStd140 {
                putVec4(invViewProjMat.m00(), invViewProjMat.m01(), invViewProjMat.m02(), invViewProjMat.m03())
                putVec4(invViewProjMat.m10(), invViewProjMat.m11(), invViewProjMat.m12(), invViewProjMat.m13())
                putVec4(invViewProjMat.m20(), invViewProjMat.m21(), invViewProjMat.m22(), invViewProjMat.m23())
                putVec4(invViewProjMat.m30(), invViewProjMat.m31(), invViewProjMat.m32(), invViewProjMat.m33())
                putVec4(viewProjMat.m00(), viewProjMat.m01(), viewProjMat.m02(), viewProjMat.m03())
                putVec4(viewProjMat.m10(), viewProjMat.m11(), viewProjMat.m12(), viewProjMat.m13())
                putVec4(viewProjMat.m20(), viewProjMat.m21(), viewProjMat.m22(), viewProjMat.m23())
                putVec4(viewProjMat.m30(), viewProjMat.m31(), viewProjMat.m32(), viewProjMat.m33())
                putVec4(wrapX, wrapY, wrapZ, timeSec)
                putVec4(clipZScale, clipZBias, reversedZ, proj22)
                putVec4(proj32, 1.0f / fullW.toFloat(), 1.0f / fullH.toFloat(), entityCount.toFloat())
                putVec4(
                    ModuleAstronautEnv.blockDarkness / 100.0f,
                    ModuleAstronautEnv.blockDesaturation / 100.0f,
                    if (ModuleAstronautEnv.wetBlocks) ModuleAstronautEnv.wetStrength / 100.0f else 0.0f,
                    if (ModuleAstronautEnv.ambientOcclusion) ModuleAstronautEnv.aoStrength / 100.0f else 0.0f,
                )
                putVec4(
                    ModuleAstronautEnv.fogStart,
                    ModuleAstronautEnv.fogEnd,
                    if (ModuleAstronautEnv.rainStreaks) ModuleAstronautEnv.rainDensity / 100.0f else 0.0f,
                    ModuleAstronautEnv.blockSmoothness / 100.0f,
                )
                putVec4(
                    (zen.r and 0xFF) / 255.0f,
                    (zen.g and 0xFF) / 255.0f,
                    (zen.b and 0xFF) / 255.0f,
                    if (ModuleAstronautEnv.darkSky) 1.0f else 0.0f,
                )
                putVec4(
                    (hor.r and 0xFF) / 255.0f,
                    (hor.g and 0xFF) / 255.0f,
                    (hor.b and 0xFF) / 255.0f,
                    if (ModuleAstronautEnv.wetBlocks && ModuleAstronautEnv.wetRipples) 1.0f else 0.0f,
                )
                for (i in 0 until MAX_MASK_ENTITIES) {
                    val r = entityRects[i]
                    putVec4(r[0], r[1], r[2], r[3])
                }
                putVec4(entityDepths[0], entityDepths[1], entityDepths[2], entityDepths[3])
            }

            mainTarget.createRenderPass({ "$LABEL Composite" }, useDepthAttachment = false).use { pass ->
                pass.setPipeline(ClientRenderPipelines.Astronaut.EnvComposite)
                pass.setUniform("SceneSampler", sceneView, linearSampler)
                pass.setUniform("BlurSampler", blurView, linearSampler)
                pass.setUniform("DepthSampler", depthView, nearestSampler)
                pass.setUniform(ClientUniformDefine.ASTRONAUT_ENV.uboName, compSlice)
                pass.draw(3, 1, 0, 0)
            }
        } catch (t: Throwable) {
            failed = true
            closeResources()
            failed = true
            logger.error("[AstronautEnv] Disabled after render failure; toggle module to retry", t)
        }
    }

    private fun collectEntityDepthRects(
        entities: Iterable<net.minecraft.world.entity.Entity>,
        camX: Double,
        camY: Double,
        camZ: Double,
        partialTicks: Float,
        viewRot: Matrix4f,
    ): Int {
        for (i in 0 until MAX_MASK_ENTITIES) {
            entityRects[i].fill(-1f)
            entityDepths[i] = 0f
            candDistSq[i] = Double.MAX_VALUE
            candEntities[i] = null
        }

        val local = mc.player
        val firstPerson = mc.options.cameraType.isFirstPerson
        for (ent in entities) {
            if (ent !is LivingEntity || !ent.isAlive || ent.isInvisible) continue
            if (firstPerson && ent === local) continue
            val ex = ent.xo + (ent.x - ent.xo) * partialTicks - camX
            val ey = ent.yo + (ent.y - ent.yo) * partialTicks + ent.bbHeight * 0.5 - camY
            val ez = ent.zo + (ent.z - ent.zo) * partialTicks - camZ
            val dSq = ex * ex + ey * ey + ez * ez
            if (dSq > 34.0 * 34.0) continue

            // Insert into top-4 nearest
            var slot = -1
            for (k in 0 until MAX_MASK_ENTITIES) {
                if (dSq < candDistSq[k]) {
                    slot = k
                    break
                }
            }
            if (slot >= 0) {
                for (k in MAX_MASK_ENTITIES - 1 downTo slot + 1) {
                    candDistSq[k] = candDistSq[k - 1]
                    candEntities[k] = candEntities[k - 1]
                }
                candDistSq[slot] = dSq
                candEntities[slot] = ent
            }
        }

        var outCount = 0
        for (k in 0 until MAX_MASK_ENTITIES) {
            val ent = candEntities[k] ?: break
            val ix = ent.xo + (ent.x - ent.xo) * partialTicks - camX
            val iy = ent.yo + (ent.y - ent.yo) * partialTicks - camY
            val iz = ent.zo + (ent.z - ent.zo) * partialTicks - camZ
            val hw = (ent.bbWidth * 0.72f).coerceAtLeast(0.45f)
            val h = (ent.bbHeight * 1.15f).coerceAtLeast(0.8f)

            val centerY = iy + h * 0.48
            val forward = -(viewRot.m02() * ix + viewRot.m12() * centerY + viewRot.m22() * iz)
            if (forward < 0.25) continue

            var minU = 2.0f
            var minV = 2.0f
            var maxU = -1.0f
            var maxV = -1.0f
            var anyInFront = false

            for (cx in intArrayOf(-1, 1)) {
                for (cy in intArrayOf(0, 1)) {
                    for (cz in intArrayOf(-1, 1)) {
                        val px = (ix + cx * hw).toFloat()
                        val py = (iy + cy * h - 0.08).toFloat()
                        val pz = (iz + cz * hw).toFloat()
                        clipTmp.set(px, py, pz, 1.0f).mul(viewProjMat)
                        if (clipTmp.w > 0.12f) {
                            anyInFront = true
                            val u = (clipTmp.x / clipTmp.w) * 0.5f + 0.5f
                            val v = (clipTmp.y / clipTmp.w) * 0.5f + 0.5f
                            minU = min(minU, u)
                            maxU = max(maxU, u)
                            minV = min(minV, v)
                            maxV = max(maxV, v)
                        }
                    }
                }
            }

            if (anyInFront && maxU > 0.0f && minU < 1.0f && maxV > 0.0f && minV < 1.0f) {
                entityRects[outCount][0] = (minU - 0.015f).coerceIn(0f, 1f)
                entityRects[outCount][1] = (minV - 0.015f).coerceIn(0f, 1f)
                entityRects[outCount][2] = (maxU + 0.015f).coerceIn(0f, 1f)
                entityRects[outCount][3] = (maxV + 0.015f).coerceIn(0f, 1f)
                entityDepths[outCount] = max(0.25f, forward.toFloat().let { if (it > 0.1f) it else sqrt(candDistSq[k]).toFloat() })
                outCount++
            }
        }
        return outCount
    }

}
