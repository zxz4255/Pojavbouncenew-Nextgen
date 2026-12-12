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

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.features.module.modules.render.rainreflection.ModuleRainReflections.SurfaceMode
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.SkyRenderState
import net.minecraft.core.BlockPos
import net.minecraft.data.AtlasIds
import net.minecraft.world.level.material.FogType
import org.joml.Matrix4f
import org.joml.Matrix4fc
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The ray starts at the actual visible surface, not a projected plane through the player.
 * All projection math uses the render camera, including third-person and detached cameras. */
object RainReflectionRenderer : MinecraftShortcuts {
    private val cfg get() = ModuleRainReflections
    private val scene = LazyRenderTargetHolder("Rain: unmodified world color", useDepth = false)
    private val vp = Matrix4f()
    private val inverse = Matrix4f()
    private val actors = arrayOfNulls<AbstractClientPlayer>(4)
    private val distances = DoubleArray(4)
    private var cache: MirrorWorld? = null
    private var levelRef: ClientLevel? = null
    private var ring: MappableRingBuffer? = null
    @Volatile private var dirty = true
    private var cooldownUntil = 0L

    fun invalidateCache() { dirty = true; cooldownUntil = 0L }
    fun dirty(pos: BlockPos) { cache?.mark(pos) }

    /** Start the per-frame glyph capture before the world feature submit handlers run. */
    @JvmStatic
    fun beginWorldFrame() { MirrorLyrics.clear() }

    @JvmStatic
    fun closeResources() {
        scene.close(); cache?.close(); cache = null; levelRef = null
        ring?.close(); ring = null; actors.fill(null); MirrorLyrics.clear()
    }

    private fun actors(level: ClientLevel, camera: CameraRenderState): Int {
        actors.fill(null)
        if (!cfg.reflectEntities) return 0
        var count = 0
        distances.fill(Double.POSITIVE_INFINITY)
        for (e in level.players()) {
            if (!e.isAlive || e.isRemoved || e.isInvisible || e.isSpectator) continue
            val d = e.position().distanceToSqr(camera.pos)
            if (d >= distances[3] || d > 4096.0) continue
            var i = 3
            while (i > 0 && distances[i-1] > d) {
                actors[i] = actors[i-1]; distances[i] = distances[i-1]; i--
            }
            actors[i] = e; distances[i] = d
            count = minOf(count+1, 4)
        }
        return count
    }

    @JvmStatic
    fun render(camera: CameraRenderState, projection: Matrix4fc?, sky: SkyRenderState?, target: RenderTarget, partial: Float) {
        if (!cfg.running) {
            if (cache != null || ring != null) closeResources()
            return
        }
        try {
            val level = mc.level ?: return
            if (System.currentTimeMillis() < cooldownUntil || cfg.strength <= 0f || target.width < 2 || target.height < 2) return
            if (camera.fogType == FogType.LAVA || camera.fogType == FogType.POWDER_SNOW) return
            // Called after LevelRenderer.render has executed its frame graph: sample the committed
            // main-target depth (including OIT's composite depth), not its temporary water-mask depth.
            val depth = target.depthTextureView ?: return
            val rain = if (cfg.onlyWhileRaining) level.getRainLevel(partial).coerceIn(0f,1f) else 1f
            val land = if (cfg.surface == SurfaceMode.WATER) 0f else rain * cfg.ground
            val water = if (cfg.surface == SurfaceMode.WATER || cfg.surface == SurfaceMode.BOTH) cfg.water else 0f
            if (land == 0f && water == 0f) return
            val proj = projection ?: camera.projectionMatrix
            vp.set(proj).mul(camera.viewRotationMatrix)
            if (abs(vp.determinant()) < 1e-10f) return
            inverse.set(vp).invert()
            if (dirty || level !== levelRef || cache?.valid == false) {
                cache?.close(); cache = null; levelRef = level; dirty = false
            }
            val grid = cache ?: MirrorWorld().also { cache = it }
            val eye = camera.pos
            grid.update(level,eye.x,eye.y,eye.z)
            val n = actors(level,camera)
            val original = scene.initAndGetNoClear(target.width, target.height)
            original.copyColorFrom(target)
            val originalView = original.colorTextureView ?: return
            val atlas = mc.atlasManager.getAtlasOrThrow(AtlasIds.BLOCKS).textureView
            val lyrics = MirrorLyrics.atlas?.let { mc.textureManager.getTexture(it).textureView }
            val worldSky = sky?.skyColor
            val fog = camera.fogData.color
            val single = RenderSystem.getDevice().deviceInfo.isZZeroToOne
            val waves = if (cfg.ripples && cfg.surface != SurfaceMode.GROUND_REFLECT) cfg.waveStrength else 0f
            val buffers = ring ?: ClientUniformDefine.RAIN_REFLECTION.createRingBuffer().also { ring = it }
            buffers.rotate()
            val data = buffers.currentBuffer().slice().writeStd140 {
                putMat4f(vp); putMat4f(inverse)
                putVec4((eye.x-grid.baseX).toFloat(), (eye.y-grid.baseY).toFloat(), (eye.z-grid.baseZ).toFloat(), cfg.traceLength.toFloat())
                putVec4(((grid.baseX shr 4) and 7).toFloat(), Math.floorMod(grid.baseY shr 4, 6).toFloat(),
                    ((grid.baseZ shr 4) and 7).toFloat(), (level.gameTime % 60000L + partial) / 20f)
                putVec4(worldSky?.x() ?: fog.x(), worldSky?.y() ?: fog.y(), worldSky?.z() ?: fog.z(), cfg.cool)
                putVec4(fog.x(), fog.y(), fog.z(), waves)
                putVec4(land,water,cfg.grazing,cfg.strength)
                putVec4(if (single) 1f else 2f, if (single) 0f else -1f, 1f, cfg.softness)
                putVec4(if (cfg.allFaces) 1f else 0f, n.toFloat(), MirrorLyrics.phrases.toFloat(), if (cfg.skyExposedOnly || cfg.checkBiome) 1f else 0f)
                putVec4(1f/target.width,1f/target.height, if (cfg.surface == SurfaceMode.GROUND_REFLECT) 1f else 0f,0f)
                for (actor in actors) {
                    if (actor == null) {
                        repeat(3) { putVec4(0f,0f,0f,0f) }
                        continue
                    }
                    val p = actor.getPosition(partial).subtract(eye)
                    val body = Math.toRadians(actor.yBodyRot.toDouble())
                    val head = Math.toRadians((actor.yHeadRot - actor.yBodyRot).toDouble())
                    val stride = cos(actor.walkAnimation.position(partial) * .6662f) * actor.walkAnimation.speed(partial)
                    putVec4(p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), actor.bbHeight)
                    putVec4(cos(body).toFloat(), sin(body).toFloat(), stride, if (actor === mc.player && mc.options.cameraType.isFirstPerson) 1f else 0f)
                    putVec4(cos(head).toFloat(), sin(head).toFloat(), Math.toRadians(actor.xRot.toDouble()).toFloat(), actor.getSwingAnimation(partial))
                }
                val planes = MirrorLyrics.planes
                for (i in planes.indices step 4) putVec4(planes[i],planes[i+1],planes[i+2],planes[i+3])
                val ink = MirrorLyrics.ink
                for (i in 0 until MirrorLyrics.glyphs*12 step 4) putVec4(ink[i],ink[i+1],ink[i+2],ink[i+3])
            }
            val nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
            val linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
            target.createRenderPass({ "Rain: world mirror" }, useDepthAttachment = false).use { pass ->
                pass.setPipeline(ClientRenderPipelines.RainReflection.Surface)
                pass.setUniform("SceneSampler",originalView,linear)
                pass.setUniform("DepthSampler",depth,nearest)
                pass.setUniform("Cells",grid.cells.textureView,nearest)
                pass.setUniform("Materials",grid.palette.textureView,nearest)
                pass.setUniform("Atlas",atlas,nearest)
                pass.setUniform("Lyrics",lyrics ?: atlas,linear)
                for (i in actors.indices) {
                    val skin = actors[i]?.skin?.body()?.texturePath()
                    pass.setUniform("Skin$i",if (skin != null) mc.textureManager.getTexture(skin).textureView else atlas,nearest)
                }
                pass.setUniform(ClientUniformDefine.RAIN_REFLECTION.uboName,data)
                pass.draw(3,1,0,0)
            }
        } catch (error: RuntimeException) {
            closeResources(); cooldownUntil = System.currentTimeMillis() + 5000L
            logger.error("[RainReflections] GPU pass failed, retrying after 5 seconds", error)
        } finally {
            actors.fill(null); MirrorLyrics.clear()
        }
    }
}
