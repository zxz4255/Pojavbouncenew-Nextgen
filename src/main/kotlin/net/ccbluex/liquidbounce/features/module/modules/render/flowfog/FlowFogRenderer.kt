package net.ccbluex.liquidbounce.features.module.modules.render.flowfog

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.material.FogType
import org.joml.Matrix4f
import java.util.Random
import kotlin.math.*

/** Four correlated 3-D lobes per bank. A fixed pool is advected once per game tick; only
 * interpolation, culling and a single instanced draw are on the variable-rate path. */
object FlowFogRenderer : MinecraftShortcuts {
    private const val LIMIT = 32
    private const val PARTS = 4
    private val config get() = ModuleFlowFog
    private val rnd = Random()
    private val cell = BlockPos.MutableBlockPos()
    private val vp = Matrix4f()
    private val inverse = Matrix4f()
    private val visible = FloatArray(LIMIT * PARTS * 8)
    private val pool = Array(LIMIT) { Bank() }
    private var ring: MappableRingBuffer? = null
    private var tick = Long.MIN_VALUE
    private var epoch = 0L
    private var failed = false
    private var worldRef: ClientLevel? = null
    private var count = 0
    private var dirty = true

    private class Bank {
        var x = 0.0; var y = 0.0; var z = 0.0
        var oldX = 0.0; var oldY = 0.0; var oldZ = 0.0
        var age = -1; var life = 0
        var seed = 0.0; var scale = 1f
        // Offsets, inverse aspect, and weight chosen once per generation.
        val form = FloatArray(PARTS * 7)
        val box=IntArray(6)
        var cellX=Int.MIN_VALUE; var cellY=Int.MIN_VALUE; var cellZ=Int.MIN_VALUE
        var refreshed=Long.MIN_VALUE
        var boxScale=0f
        var revision=-1
        fun copyPosition() { oldX = x; oldY = y; oldZ = z }
    }

    private var revision = 0
    fun blockChanged() { revision++ }
    fun reset() { dirty = true; failed = false; worldRef = null; revision++ }

    /**
     * Expand a conservative empty box around the source. Checking complete slabs (not just
     * the six centre rays) matters at the corner of two rooms. Even if a near side of a
     * long lobe overlaps the camera, a wall between the source and the camera cuts it off.
     * The cached box does not move with the camera. Scene depth also clips individual rays.
     */
    private fun contain(bank: Bank, level: ClientLevel, limit: Float) {
        val cx=Mth.floor(bank.x);val cy=Mth.floor(bank.y);val cz=Mth.floor(bank.z)
        val age=tick-bank.refreshed
        if (bank.cellX==cx && bank.cellY==cy && bank.cellZ==cz && bank.boxScale==limit &&
            age in 0L..15L && (bank.revision==revision || age<2L)) return
        bank.revision=revision;bank.refreshed=tick;bank.boxScale=limit
        bank.cellX=cx;bank.cellY=cy;bank.cellZ=cz
        val box=bank.box
        box[0]=cx;box[1]=cy;box[2]=cz;box[3]=cx+1;box[4]=cy+1;box[5]=cz+1
        // Include the maximum offset for the gust, so breathing does not trigger rebuilds.
        var horizontal=0f;var vertical=0f
        for (i in bank.form.indices step 7) {
            val f=bank.form
            horizontal=maxOf(horizontal,abs(f[i])+0.8f+f[i+3]*1.24f,abs(f[i+2])+.49f+f[i+5])
            vertical=max(vertical,abs(f[i+1])+.52f+f[i+4]/.76f)
        }
        val sx=ceil(horizontal*limit).toInt()+1;val sy=ceil(vertical*limit).toInt()+1
        var mask=0
        for(j in 1..max(sx,sy)) {
            if (j<=sx) for (i in 0..3) {
                if ((mask and (1 shl i))!=0) continue
                val axis=if(i<2) 0 else 2
                val sign=if(i%2==0) -1 else 1
                if (!extend(level,box,axis,sign)) mask=mask or (1 shl i)
            }
            if(mask==15) break
        }
        // Vertical expansion last keeps floor and ceiling planes from flattening the drift.
        for (sign in -1..1 step 2) for (j in 1..sy) if (!extend(level,box,1,sign)) break
    }

    private fun extend(level: ClientLevel, bounds: IntArray, axis: Int, sign: Int): Boolean {
        val i=if(sign<0) axis else axis+3
        val q=if(sign<0) bounds[i]-1 else bounds[i]
        val x0=if(axis==0) q else bounds[0];val x1=if(axis==0) q+1 else bounds[3]
        val y0=if(axis==1) q else bounds[1];val y1=if(axis==1) q+1 else bounds[4]
        val z0=if(axis==2) q else bounds[2];val z1=if(axis==2) q+1 else bounds[5]
        for (y in y0 until y1) for(z in z0 until z1) for(x in x0 until x1) {
            cell.set(x,y,z)
            if(!level.isLoaded(cell)) return false
            val state=level.getBlockState(cell)
            if (!state.isAir && (!state.fluidState.isEmpty || !state.getCollisionShape(level,cell).isEmpty)) return false
        }
        bounds[i]+=sign
        return true
    }

    @JvmStatic
    fun closeResources() {
        ring?.close(); ring = null
        worldRef = null
        reset()
    }

    private fun open(level: ClientLevel, x: Double, y: Double, z: Double): Boolean {
        cell.set(Mth.floor(x), Mth.floor(y), Mth.floor(z))
        if (!level.isLoaded(cell)) return false
        val state = level.getBlockState(cell)
        return state.isAir || (state.fluidState.isEmpty && state.getCollisionShape(level, cell).isEmpty)
    }

    private fun spawn(b: Bank, level: ClientLevel, px: Double, py: Double, pz: Double, warm: Boolean) {
        b.age = -1
        val radius = config.radius.toDouble()
        repeat(6) {
            val yaw = rnd.nextDouble() * 2 * PI
            val length = sqrt(rnd.nextDouble()) * radius * 0.96
            val x = px + length * cos(yaw)
            val z = pz + length * sin(yaw)
            val y = py + (rnd.nextDouble() - rnd.nextDouble()) * config.spread
            if (length * length + (y - py) * (y - py) >= radius * radius || !open(level, x, y, z)) return@repeat
            b.x = x; b.y = y; b.z = z; b.copyPosition()
            b.seed = rnd.nextDouble() * 6.283185
            b.life = 260 + rnd.nextInt(340)
            b.age = if (warm) 42 + rnd.nextInt(b.life - 84) else 0
            b.cellX = Int.MIN_VALUE
            b.scale = 0.72f + 0.57f * rnd.nextFloat()
            for (i in 0 until PARTS) {
                val off = 7 * i
                val skew = if (i == 0) 0f else 1f
                b.form[off] = skew * (rnd.nextFloat() - .5f) * 5.8f
                b.form[off+1] = skew * (rnd.nextFloat() - .5f) * 1.9f
                b.form[off+2] = skew * (rnd.nextFloat() - .5f) * 5.1f
                val core = if (i == 0) 1.32f else .87f
                b.form[off+3] = core * (2.25f + rnd.nextFloat() * 2.15f)
                b.form[off+4] = core * (1.12f + rnd.nextFloat() * 1.25f)
                b.form[off+5] = core * (2.1f + rnd.nextFloat() * 2.1f)
                b.form[off+6] = .50f + rnd.nextFloat() * .52f
            }
            return
        }
    }

    private fun advance(level: ClientLevel, px: Double, py: Double, pz: Double, initial: Boolean) {
        val radius = config.radius.toDouble()
        val angle = Math.toRadians(config.wind.toDouble())
        val vx = cos(angle); val vz = sin(angle)
        val speed = config.speed / 20.0
        val turb = config.gust
        for (i in pool.indices) {
            val b = pool[i]
            if (i >= config.banks) { b.age = -1; continue }
            val dx = b.x - px; val dy = b.y - py; val dz = b.z - pz
            if (initial || b.age < 0 || ++b.age >= b.life || dx*dx + dy*dy + dz*dz > radius * radius ||
                !open(level, b.x, b.y, b.z)) {
                spawn(b, level, px, py, pz, initial)
                continue
            }
            b.copyPosition()
            val t = (tick - epoch) * .021 + b.seed
            val x = b.x + speed * (vx + turb * sin(t + b.z * .125))
            val z = b.z + speed * (vz + turb * cos(t * .71 + b.x * .13))
            val y = b.y + speed * .31 * turb * sin(t * 1.37)
            // Sweep separately: the largest step is 0.375 blocks and blocked axes slide.
            if (open(level, x, b.y, b.z)) b.x = x
            if (open(level, b.x, y, b.z)) b.y = y
            if (open(level, b.x, b.y, z)) b.z = z
        }
    }

    private fun uploadVisible(level: ClientLevel, camera: CameraRenderState, partial: Float, px: Double, py: Double, pz: Double) {
        val pos = camera.pos
        count = 0
        val radius = config.radius
        for (i in 0 until config.banks) {
            val b = pool[i]
            if (b.age < 0) continue
            val x = b.oldX + (b.x - b.oldX) * partial
            val y = b.oldY + (b.y - b.oldY) * partial
            val z = b.oldZ + (b.z - b.oldZ) * partial
            val dx = x - px; val dy = y - py; val dz = z - pz
            val radial = ((radius - sqrt(dx*dx + dy*dy + dz*dz).toFloat()) / min(3.5f, radius * 0.42f)).coerceIn(0f, 1f)
            val age = b.age + partial
            val a = (min(age, b.life-age) / 38f).coerceIn(0f, 1f) * radial
            if (a < .002f) continue
            val amp = a*a*(3f - 2f*a)
            val t = ((tick - epoch) + partial.toDouble()) * .019 * config.speed + b.seed
            val scl = b.scale * config.size
            contain(b,level,scl)
            val f = b.form
            for (j in 0 until PARTS) {
                val o = j*7
                val w = sin(t + j*1.79).toFloat() * config.gust
                val ripple = 1f + .16f * w
                val ox = (x - pos.x).toFloat() + (f[o] + w * .52f) * scl
                val oy = (y - pos.y).toFloat() + (f[o+1] + .34f * w) * scl
                val oz = (z - pos.z).toFloat() + (f[o+2] - .32f * w) * scl
                val rx = f[o+3] * scl * ripple; val ry = f[o+4] * scl / ripple; val rz = f[o+5] * scl
                if (!vp.testAab(ox-rx, oy-ry, oz-rz, ox+rx, oy+ry, oz+rz)) continue
                val n = 8 * count++
                visible[n] = ox; visible[n+1] = oy; visible[n+2] = oz; visible[n+3] = f[o+6]*amp
                visible[n+4] = rx; visible[n+5] = ry; visible[n+6] = rz; visible[n+7] = i.toFloat()
            }
        }
    }

    @JvmStatic
    fun render(camera: CameraRenderState, projection: Matrix4f, target: RenderTarget, partial: Float) {
        if (!config.running) { if (ring!=null) closeResources();return }
        if (failed || config.density == 0f || config.tint.a == 0) return
        val level = mc.level ?: return
        val p = mc.player ?: return
        val depth = target.depthTextureView ?: return
        if (mc.gameRenderer.mainCamera().fluidInCamera != FogType.NONE) return
        try {
            val initial = dirty || level !== worldRef
            if (initial) {
                dirty = false; worldRef = level; epoch = level.gameTime
                rnd.setSeed(config.seed.toLong())
            }
            val px = Mth.lerp(partial.toDouble(), p.xo, p.x)
            val py = Mth.lerp(partial.toDouble(), p.yo, p.y)
            val pz = Mth.lerp(partial.toDouble(), p.zo, p.z)
            if (initial || tick != level.gameTime) {
                tick = level.gameTime
                advance(level, px, py + 1.0, pz, initial)
            }
            vp.set(projection).mul(camera.viewRotationMatrix)
            if (abs(vp.determinant()) < 1e-12f) return
            uploadVisible(level,camera, partial, px, py, pz)
            if (count == 0) return
            val ubo = ring ?: ClientUniformDefine.FLOW_FOG.createRingBuffer().also { ring = it }
            ubo.rotate()
            val c = config.tint
            val single = RenderSystem.getDevice().deviceInfo.isZZeroToOne
            val data = ubo.currentBuffer().slice().writeStd140 {
                putMat4f(vp); putMat4f(inverse.set(vp).invert())
                putVec4((px-camera.pos.x).toFloat(), (py-camera.pos.y).toFloat(), (pz-camera.pos.z).toFloat(), config.radius)
                putVec4(c.r/255f, c.g/255f, c.b/255f, config.density * (c.a/255f) * .175f)
                putVec4(if (single) 1f else 2f, if (single) 0f else -1f, 0f, 0f)
                for (b in pool) {
                    val box=b.box
                    putVec4((box[0]-camera.pos.x).toFloat(),(box[1]-camera.pos.y).toFloat(),(box[2]-camera.pos.z).toFloat(),0f)
                    putVec4((box[3]-camera.pos.x).toFloat(),(box[4]-camera.pos.y).toFloat(),(box[5]-camera.pos.z).toFloat(),0f)
                }
                for (i in 0 until count*8 step 4) putVec4(visible[i], visible[i+1], visible[i+2], visible[i+3])
            }
            // Read-only scene depth, never attached while sampled. No full-frame color or depth copy.
            target.createRenderPass({ "FlowFog: analytic banks" }, useDepthAttachment = false).use { pass ->
                pass.setPipeline(ClientRenderPipelines.FlowFog.Mist)
                pass.setUniform("DepthSampler", depth, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST))
                pass.setUniform(ClientUniformDefine.FLOW_FOG.uboName, data)
                pass.draw(6, count, 0, 0)
            }
        } catch (error: RuntimeException) {
            closeResources(); failed = true
            logger.error("[FlowFog] Could not draw banks. Toggle the module to retry.", error)
        }
    }
}
