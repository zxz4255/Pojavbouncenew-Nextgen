package net.ccbluex.liquidbounce.features.module.modules.render.rainreflection

import net.minecraft.resources.Identifier
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.max
import kotlin.math.min

/** Shares the *actual* world lyric atlas and phrase basis. The 2-D HUD is never captured. */
internal object MirrorLyrics {
    var atlas: Identifier? = null; private set
    var phrases = 0; private set
    var glyphs = 0; private set
    val planes = FloatArray(8 * 20)
    val ink = FloatArray(128 * 12)
    private val axis = Vector3f()
    private val orientation = Quaternionf()

    fun clear() { phrases = 0; glyphs = 0; atlas = null }

    fun begin(id: Identifier, x: Float, y: Float, z: Float, camera: Quaternionf, tilt: Quaternionf,
              scale: Float, base: Int, active: Int, dim: Float): Boolean {
        if (!ModuleRainReflections.running || !ModuleRainReflections.reflectLyrics ||
            phrases >= 8 || glyphs >= 128 || (atlas != null && id != atlas) || scale <= 0f) return false
        atlas = id
        val i = 20*phrases++
        orientation.set(camera).mul(tilt)
        planes[i] = x; planes[i+1] = y; planes[i+2] = z; planes[i+3] = glyphs.toFloat()
        axis.set(1f,0f,0f).rotate(orientation).div(scale)
        planes[i+4] = axis.x; planes[i+5] = axis.y; planes[i+6] = axis.z; planes[i+7] = glyphs.toFloat()
        axis.set(0f,-1f,0f).rotate(orientation).div(scale)
        planes[i+8] = axis.x; planes[i+9] = axis.y; planes[i+10] = axis.z; planes[i+11] = dim
        planes[i+12] = 1e6f; planes[i+13] = 1e6f; planes[i+14] = -1e6f; planes[i+15] = -1e6f
        planes[i+16] = (base and 0xFFFFFF).toFloat(); planes[i+17] = (active and 0xFFFFFF).toFloat()
        return true
    }

    fun glyph(x: Float,y: Float,w: Float,h: Float,u0: Float,v0: Float,u1: Float,v1: Float,fill: Float,alpha: Float) {
        if (glyphs >= 128 || w <= 0f || h <= 0f) return
        val i = 12*glyphs++
        ink[i]=x; ink[i+1]=y; ink[i+2]=x+w; ink[i+3]=y+h
        ink[i+4]=u0; ink[i+5]=v0; ink[i+6]=u1; ink[i+7]=v1
        ink[i+8]=fill; ink[i+9]=alpha
        val p = 20*(phrases-1)
        planes[p+7]=glyphs.toFloat()
        planes[p+12]=min(planes[p+12],x); planes[p+13]=min(planes[p+13],y)
        planes[p+14]=max(planes[p+14],x+w); planes[p+15]=max(planes[p+15],y+h)
    }
}
