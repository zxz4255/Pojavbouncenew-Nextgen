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

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.renderpearl.api.textures.FilterMode
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.utils.render.begin
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.mesh.MeshDraw.DefaultUploader.bindAndDraw
import net.ccbluex.liquidbounce.render.mesh.MeshDraw.DefaultUploader.toMeshDraw
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.util.Mth
import net.minecraft.world.level.material.FogType
import org.joml.Matrix4f
import java.util.function.Supplier
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 100% faithful port of NeoRaven's `FloatingFogRenderer`:
 *   - Half-resolution 20-step volumetric mist (`floating_fog_volume.fsh`)
 *   - Full-resolution 4-tap bilateral depth-aware upsample (`floating_fog_composite.fsh`)
 *   - Independently depth-tested SplitMix64 3D floating motes (`floating_fog_mote.vsh/.fsh`)
 */
object FloatingFogRenderer : MinecraftShortcuts {

    private const val LABEL = "${LiquidBounce.CLIENT_NAME} FloatingFog"
    private const val CELL_XZ = 8.0f
    private const val CELL_Y = 4.5f
    private const val NOISE_PERIOD = 128
    private const val PARTICLE_CELL = 4.0

    private val depthCopyTarget = LazyRenderTargetHolder("$LABEL Depth", useDepth = true)
    private val fogVolumeTarget = LazyRenderTargetHolder("$LABEL Volume", useDepth = false)

    private var volumeRing: MappableRingBuffer? = null
    private var compositeRing: MappableRingBuffer? = null
    private var moteRing: MappableRingBuffer? = null
    private var moteBuilder: ByteBufferBuilder? = null

    private var failed = false
    private var trackedLevel: ClientLevel? = null
    private var previousFrameNs = 0L
    private var drift = 0.0

    private val viewProjMat = Matrix4f()
    private val invViewProjMat = Matrix4f()
    private val invViewMat = Matrix4f()

    private val nearestSampler by lazy(LazyThreadSafetyMode.NONE) {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
    }

    fun reset() {
        failed = false
        previousFrameNs = 0L
    }

    @JvmStatic
    fun closeResources() {
        depthCopyTarget.close()
        fogVolumeTarget.close()
        volumeRing?.close(); volumeRing = null
        compositeRing?.close(); compositeRing = null
        moteRing?.close(); moteRing = null
        moteBuilder?.close(); moteBuilder = null
        trackedLevel = null
        previousFrameNs = 0L
        drift = 0.0
        failed = false
    }

    private fun ensureResources() {
        if (volumeRing == null) {
            volumeRing = ClientUniformDefine.FLOATING_FOG_VOLUME.createRingBuffer(Supplier { "$LABEL Volume UBO" })
        }
        if (compositeRing == null) {
            compositeRing = ClientUniformDefine.FLOATING_FOG_COMPOSITE.createRingBuffer(Supplier { "$LABEL Composite UBO" })
        }
        if (moteRing == null) {
            moteRing = ClientUniformDefine.FLOATING_FOG_MOTE.createRingBuffer(Supplier { "$LABEL Mote UBO" })
        }
        if (moteBuilder == null) {
            moteBuilder = ByteBufferBuilder(64 * 1024)
        }
    }

    @JvmStatic
    fun render(
        cameraState: CameraRenderState,
        projectionMatrix: Matrix4f,
        mainTarget: RenderTarget,
        partialTicks: Float,
    ) {
        if (failed || !ModuleFloatingFog.running) return
        val level = mc.level ?: return
        val player = mc.player ?: return

        // Exact NeoRaven liquid viewpoint skip
        val camFluid = mc.gameRenderer.mainCamera().fluidInCamera
        if (camFluid == FogType.WATER || camFluid == FogType.LAVA) return

        val density = ModuleFloatingFog.fogDensity / 100.0f
        val range = ModuleFloatingFog.fogRange
        val speed = ModuleFloatingFog.driftSpeed / 100.0f
        val drawParticles = ModuleFloatingFog.floatingParticles
        if (density <= 0.0f && !drawParticles) return

        val fullW = mainTarget.width
        val fullH = mainTarget.height
        if (fullW < 2 || fullH < 2 || !mainTarget.hasDepth()) return

        try {
            ensureResources()

            val viewRot = cameraState.viewRotationMatrix
            viewProjMat.set(projectionMatrix).mul(viewRot)
            if (abs(viewProjMat.determinant()) < 1.0e-12f) return
            invViewProjMat.set(viewProjMat).invert()
            invViewMat.set(viewRot).invert()

            if (trackedLevel !== level) {
                trackedLevel = level
                previousFrameNs = 0L
                drift = 0.0
            }
            val nowNs = System.nanoTime()
            if (previousFrameNs != 0L && !mc.isPaused) {
                drift += min(0.1, (nowNs - previousFrameNs) * 1.0e-9) * speed
            }
            previousFrameNs = nowNs

            val camPos = cameraState.pos
            val px = Mth.lerp(partialTicks.toDouble(), player.xo, player.x)
            val py = Mth.lerp(partialTicks.toDouble(), player.yo, player.y)
            val pz = Mth.lerp(partialTicks.toDouble(), player.zo, player.z)

            val col = ModuleFloatingFog.color
            val cr = (col.r and 0xFF) / 255.0f
            val cg = (col.g and 0xFF) / 255.0f
            val cb = (col.b and 0xFF) / 255.0f

            if (density > 0.0f) {
                drawVolumePass(fullW, fullH, mainTarget, projectionMatrix, camPos.x, camPos.y, camPos.z, px, py, pz, density, range, cr, cg, cb)
            }
            if (drawParticles) {
                drawMotesPass(mainTarget, projectionMatrix, viewRot, camPos.x, camPos.y, camPos.z, py, range, cr, cg, cb)
            }
        } catch (t: Throwable) {
            failed = true
            closeResources()
            failed = true
            logger.error("[FloatingFog] Disabled after render failure; toggle module to retry", t)
        }
    }

    @Suppress("LongParameterList")
    private fun drawVolumePass(
        fullW: Int,
        fullH: Int,
        mainTarget: RenderTarget,
        projectionMatrix: Matrix4f,
        camX: Double,
        camY: Double,
        camZ: Double,
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        density: Float,
        range: Float,
        cr: Float,
        cg: Float,
        cb: Float,
    ) {
        val volRing = volumeRing ?: return
        val compRing = compositeRing ?: return

        val depthCopy = depthCopyTarget.initAndGet(fullW, fullH)
        depthCopy.copyDepthFrom(mainTarget)
        val depthView = depthCopy.depthTextureView ?: return

        val fogW = (fullW + 1) / 2
        val fogH = (fullH + 1) / 2
        val fogTarget = fogVolumeTarget.initAndGet(fogW, fogH)

        val proj22 = projectionMatrix.m22()
        val proj32 = projectionMatrix.m32()
        val zeroToOne = abs(proj22) < 0.25f
        val clipZScale = if (zeroToOne) 1.0f else 2.0f
        val clipZBias = if (zeroToOne) 0.0f else -1.0f
        val reversedZ = if (proj32 > 0.0f) 1.0f else 0.0f

        volRing.rotate()
        val volSlice = volRing.currentBuffer().slice()
        volSlice.writeStd140 {
            putVec4(invViewProjMat.m00(), invViewProjMat.m01(), invViewProjMat.m02(), invViewProjMat.m03())
            putVec4(invViewProjMat.m10(), invViewProjMat.m11(), invViewProjMat.m12(), invViewProjMat.m13())
            putVec4(invViewProjMat.m20(), invViewProjMat.m21(), invViewProjMat.m22(), invViewProjMat.m23())
            putVec4(invViewProjMat.m30(), invViewProjMat.m31(), invViewProjMat.m32(), invViewProjMat.m33())
            putVec4((playerX - camX).toFloat(), (playerY + 1.0 - camY).toFloat(), (playerZ - camZ).toFloat(), 0.0f)
            putVec4(
                noiseOrigin(camX - drift * 0.78, CELL_XZ),
                noiseOrigin(camY - drift * 0.16, CELL_Y),
                noiseOrigin(camZ + drift * 0.36, CELL_XZ),
                0.0f,
            )
            putVec4(cr, cg, cb, density)
            putVec4(range, clipZScale, clipZBias, reversedZ)
        }

        fogTarget.createRenderPass({ "$LABEL Volume" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.FloatingFog.Volume)
            pass.setUniform("DepthSampler", depthView, nearestSampler)
            pass.setUniform(ClientUniformDefine.FLOATING_FOG_VOLUME.uboName, volSlice)
            pass.draw(3, 1, 0, 0)
        }
        val fogView = fogTarget.colorTextureView ?: return

        compRing.rotate()
        val compSlice = compRing.currentBuffer().slice()
        compSlice.writeStd140 {
            putVec4(fogW.toFloat(), fogH.toFloat(), proj22, proj32)
            putVec4(clipZScale, clipZBias, reversedZ, 0.0f)
        }

        mainTarget.createRenderPass({ "$LABEL Composite" }, useDepthAttachment = false).use { pass ->
            pass.setPipeline(ClientRenderPipelines.FloatingFog.Composite)
            pass.setUniform("DepthSampler", depthView, nearestSampler)
            pass.setUniform("FogSampler", fogView, nearestSampler)
            pass.setUniform(ClientUniformDefine.FLOATING_FOG_COMPOSITE.uboName, compSlice)
            pass.draw(3, 1, 0, 0)
        }
    }

    @Suppress("LongParameterList")
    private fun drawMotesPass(
        mainTarget: RenderTarget,
        projectionMatrix: Matrix4f,
        viewRot: Matrix4f,
        eyeX: Double,
        eyeY: Double,
        eyeZ: Double,
        playerY: Double,
        range: Float,
        cr: Float,
        cg: Float,
        cb: Float,
    ) {
        val mRing = moteRing ?: return
        val builder = moteBuilder ?: return

        val span = min(range * 0.66, 36.0)
        val spanSq = span * span
        val windX = drift * 1.08
        val windY = drift * 0.24
        val windZ = -drift * 0.5

        val minX = cell(eyeX - windX - span)
        val maxX = cell(eyeX - windX + span)
        val minY = cell(playerY - windY - 13.0)
        val maxY = cell(playerY - windY + 16.0)
        val minZ = cell(eyeZ - windZ - span)
        val maxZ = cell(eyeZ - windZ + span)

        val vm00 = viewRot.m00().toDouble(); val vm10 = viewRot.m10().toDouble(); val vm20 = viewRot.m20().toDouble()
        val vm01 = viewRot.m01().toDouble(); val vm11 = viewRot.m11().toDouble(); val vm21 = viewRot.m21().toDouble()
        val vm02 = viewRot.m02().toDouble(); val vm12 = viewRot.m12().toDouble(); val vm22 = viewRot.m22().toDouble()

        val cm00 = invViewMat.m00().toDouble(); val cm01 = invViewMat.m01().toDouble(); val cm02 = invViewMat.m02().toDouble()
        val cm10 = invViewMat.m10().toDouble(); val cm11 = invViewMat.m11().toDouble(); val cm12 = invViewMat.m12().toDouble()

        val pm00 = abs(projectionMatrix.m00().toDouble())
        val pm11 = abs(projectionMatrix.m11().toDouble())

        builder.clear()
        val vc = builder.begin(ClientRenderPipelines.FloatingFog.Mote)
        var quadCount = 0

        for (cy in minY..maxY) {
            for (cz in minZ..maxZ) {
                for (cx in minX..maxX) {
                    val hash = seed(cx, cy, cz)
                    val phase = fraction(hash, 30) * (2.0 * Math.PI) + drift * 0.56
                    val px = (cx + fraction(hash, 0)) * PARTICLE_CELL + windX + 0.55 * sin(phase)
                    val py = (cy + fraction(hash, 10)) * PARTICLE_CELL + windY + 0.35 * cos(phase)
                    val pz = (cz + fraction(hash, 20)) * PARTICLE_CELL + windZ + 0.55 * cos(phase)

                    val dx = px - eyeX
                    val dy = py - eyeY
                    val dz = pz - eyeZ
                    val forward = -(vm02 * dx + vm12 * dy + vm22 * dz)
                    val distance2 = dx * dx + dy * dy + dz * dz
                    if (forward < 0.55 || distance2 >= spanSq) continue

                    val side = vm00 * dx + vm10 * dy + vm20 * dz
                    val up = vm01 * dx + vm11 * dy + vm21 * dz
                    if (abs(side * pm00) > forward + 0.24 || abs(up * pm11) > forward + 0.24) continue

                    val distance = sqrt(distance2)
                    val fade = smooth((distance - 0.75) / 2.5) *
                        smooth((span - distance) / 10.0) *
                        smooth((14.0 - abs(py - playerY - 1.0)) / 7.0)
                    val strength = fraction(hash, 40).toFloat()
                    val alpha = (fade * (0.36 + 0.55 * strength)).toFloat()
                    if (alpha < 0.01f) continue

                    val size = 0.034 + 0.104 * strength * strength
                    val tilt = phase * 0.38
                    val a = cos(tilt)
                    val b = sin(tilt)
                    val rx = (size * (cm00 * a + cm10 * b)).toFloat()
                    val ry = (size * (cm01 * a + cm11 * b)).toFloat()
                    val rz = (size * (cm02 * a + cm12 * b)).toFloat()
                    val ux = (size * 0.60 * (cm10 * a - cm00 * b)).toFloat()
                    val uy = (size * 0.60 * (cm11 * a - cm01 * b)).toFloat()
                    val uz = (size * 0.60 * (cm12 * a - cm02 * b)).toFloat()

                    val fx = dx.toFloat()
                    val fy = dy.toFloat()
                    val fz = dz.toFloat()

                    vc.addVertex(fx - rx - ux, fy - ry - uy, fz - rz - uz).setUv(0f, 0f).setColor(1f, 1f, 1f, alpha)
                    vc.addVertex(fx + rx - ux, fy + ry - uy, fz + rz - uz).setUv(1f, 0f).setColor(1f, 1f, 1f, alpha)
                    vc.addVertex(fx + rx + ux, fy + ry + uy, fz + rz + uz).setUv(1f, 1f).setColor(1f, 1f, 1f, alpha)
                    vc.addVertex(fx - rx + ux, fy - ry + uy, fz - rz + uz).setUv(0f, 1f).setColor(1f, 1f, 1f, alpha)
                    quadCount++
                }
            }
        }

        if (quadCount <= 0) return

        mRing.rotate()
        val mSlice = mRing.currentBuffer().slice()
        mSlice.writeStd140 {
            putVec4(viewProjMat.m00(), viewProjMat.m01(), viewProjMat.m02(), viewProjMat.m03())
            putVec4(viewProjMat.m10(), viewProjMat.m11(), viewProjMat.m12(), viewProjMat.m13())
            putVec4(viewProjMat.m20(), viewProjMat.m21(), viewProjMat.m22(), viewProjMat.m23())
            putVec4(viewProjMat.m30(), viewProjMat.m31(), viewProjMat.m32(), viewProjMat.m33())
            putVec4(cr, cg, cb, 1.0f)
        }

        vc.build()?.use { meshData ->
            val meshDraw = meshData.toMeshDraw(ClientRenderPipelines.FloatingFog.Mote)
            mainTarget.createRenderPass({ "$LABEL Motes" }, useDepthAttachment = true).use { pass ->
                pass.setPipeline(ClientRenderPipelines.FloatingFog.Mote)
                pass.setUniform(ClientUniformDefine.FLOATING_FOG_MOTE.uboName, mSlice)
                pass.bindAndDraw(meshDraw)
            }
        }
    }

    private fun noiseOrigin(position: Double, cellSize: Float): Float {
        val cell = position / cellSize
        return (cell - NOISE_PERIOD * floor(cell / NOISE_PERIOD)).toFloat()
    }

    private fun cell(value: Double): Int = Mth.floor(value / PARTICLE_CELL)

    @Suppress("MagicNumber")
    private fun seed(x: Int, y: Int, z: Int): Long {
        var hash = x.toLong() * -0x61c8864680b583ebL xor
            (y.toLong() * 0x632be59bd9b4e019L) xor
            (z.toLong() * -0x6b2fb644ecceee15L)
        hash = (hash xor (hash ushr 30)) * -0x40a7b892e31b1a47L
        hash = (hash xor (hash ushr 27)) * -0x6b2fb644ecceee15L
        return hash xor (hash ushr 31)
    }

    private fun fraction(hash: Long, shift: Int): Double =
        ((hash ushr shift) and 1023L) / 1024.0

    private fun smooth(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

}
