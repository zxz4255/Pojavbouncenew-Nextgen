package net.ccbluex.liquidbounce.features.module.modules.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.renderpearl.api.buffers.GpuBuffer
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.setPipeline
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.begin
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.renderer.MappableRingBuffer
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Matrix4fc
import java.nio.ByteOrder

/** Reuses the original per-stalk simulation and all of its material decisions. The dynamic
 * stream is 80 bytes/stalk (rather than 30, 87 or 168 position + color vertices). Sequential
 * batches preserve the insertion order, including alpha blending across LOD boundaries. */
object LilyInstances {
    private const val PAGE = 192
    private val sizes = intArrayOf(168,87,30)
    private val vp = Matrix4f()
    private val frustum = FrustumIntersection()
    private var prepared = false
    private var failed = false
    private var mesh: GpuBuffer? = null
    private var stream = IntArray(20*PAGE*4)
    private var plants = 0
    private val pages = ArrayList<MappableRingBuffer>()

    @JvmStatic
    fun setMatrices(projection: Matrix4fc, view: Matrix4fc) {
        prepared = ModuleSpiderLily.running
        if (prepared) {
            vp.set(projection).mul(view)
            frustum.set(vp, false)
        } else if (mesh != null) closeResources()
    }

    @JvmStatic
    fun closeResources() {
        mesh?.close(); mesh=null
        for (b in pages) b.close()
        pages.clear(); plants=0; failed=false; prepared=false
    }

    fun retry() { failed=false }

    private fun bake() {
        val shape = ClientUniformDefine.LILY_MESH.createSingleBuffer()
        try {
            ByteBufferBuilder(8192).use { arena ->
                val builder = arena.begin(ClientRenderPipelines.triangles(false))
                for (lod in 0..2) ModuleSpiderLily.unitMesh(builder,lod)
                checkNotNull(builder.build()).use { built ->
                    val vertex = built.vertexBuffer().order(ByteOrder.nativeOrder())
                    check(vertex.remaining() == sizes.sum()*16)
                    shape.writeStd140 {
                        for (i in 0 until sizes.sum()) {
                            val offset = vertex.position()+i*16
                            // The tag is replicated to RGB, independent of native color layout.
                            putVec4(vertex.getFloat(offset),vertex.getFloat(offset+4),vertex.getFloat(offset+8),
                                (vertex.get(offset+12).toInt() and 255).toFloat())
                        }
                    }
                }
            }
            mesh = shape.buffer()
        } catch (ex: RuntimeException) {
            shape.buffer().close(); throw ex
        }
    }

    fun begin(): Boolean {
        plants=0
        if (!prepared || failed || !ModuleSpiderLily.instanced) return false
        return try {
            if (RenderSystem.getCompiledPipelineNullable(ClientRenderPipelines.Lily.Field) == null) return false
            if (mesh == null) bake()
            true
        } catch (ex: RuntimeException) {
            failed=true; logger.warn("[SpiderLily] Using CPU mesh emitter",ex); false
        }
    }

    // Bound: 0.42 sub-cell offset + scale*(0.07 lean + 0.2 wind + 0.24 step + 0.36 stamen).
    fun visible(x: Float,y: Float,z: Float,scale: Float): Boolean {
        val h = .50f + scale * .92f
        return !prepared || frustum.testAab(x-h,y-.04f,z-h,x+h,y+.84f*scale,z+h)
    }

    @Suppress("LongParameterList")
    fun add(x: Float, y: Float, z: Float, height: Float, swayX: Float, swayZ: Float, sw0: Float, sw1: Float,
            radius: Float, cos: Float, sin: Float, lod: Int, stemRoot: Int, stemMid: Int, stemTop: Int,
            core: Int, mid: Int, tip: Int, stamen: Int, anther: Int) {
        var i = 20*plants++
        if (i >= stream.size) stream=stream.copyOf(stream.size*2)
        val b=stream
        b[i++]=x.toRawBits(); b[i++]=y.toRawBits(); b[i++]=z.toRawBits(); b[i++]=height.toRawBits()
        b[i++]=swayX.toRawBits(); b[i++]=swayZ.toRawBits(); b[i++]=sw0.toRawBits(); b[i++]=sw1.toRawBits()
        b[i++]=radius.toRawBits(); b[i++]=cos.toRawBits(); b[i++]=sin.toRawBits(); b[i++]=lod.toFloat().toRawBits()
        b[i++]=stemRoot; b[i++]=stemMid; b[i++]=stemTop; b[i++]=core
        b[i++]=mid; b[i++]=tip; b[i++]=stamen; b[i]=anther
    }

    fun draw(target: RenderTarget) {
        if (plants == 0) return
        val shape = mesh ?: return
        val count=(plants+PAGE-1)/PAGE
        try {
            while(pages.size < count) pages.add(ClientUniformDefine.LILY_FIELD.createRingBuffer())
            for (i in 0 until count) {
                val first=i*PAGE; val last=minOf(first+PAGE,plants)
                val ring=pages[i]; ring.rotate()
                ring.currentBuffer().slice().writeStd140 {
                    putMat4f(vp)
                    for (j in first*20 until last*20) putInt(stream[j])
                }
            }
            target.createRenderPass({ "SpiderLily: instance batches" },useDepthAttachment=true).use { pass ->
                pass.setPipeline(ClientRenderPipelines.Lily.Field)
                pass.setUniform(ClientUniformDefine.LILY_MESH.uboName,shape.slice())
                for (i in 0 until count) {
                    val first=i*PAGE; val last=minOf(first+PAGE,plants)
                    var lod=2
                    for (j in first until last) {
                        lod=minOf(lod,Float.fromBits(stream[j*20+11]).toInt())
                        if (lod==0) break
                    }
                    pass.setUniform(ClientUniformDefine.LILY_FIELD.uboName,pages[i].currentBuffer().slice())
                    pass.draw(sizes[lod],last-first,0,0)
                }
            }
        } catch (ex: RuntimeException) {
            failed = true; logger.warn("[SpiderLily] Instance rendering unavailable. Restoring the CPU path.",ex)
        }
    }
}
