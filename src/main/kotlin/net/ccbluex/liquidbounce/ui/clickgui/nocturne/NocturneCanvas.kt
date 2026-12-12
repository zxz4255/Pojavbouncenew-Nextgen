package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleClickGui
import net.ccbluex.liquidbounce.ui.clickgui.glass.ClickGuiGlassBackdrop
import net.ccbluex.liquidbounce.ui.clickgui.setting.SettingOverlayManager
import net.ccbluex.liquidbounce.ui.common.UiDraw
import net.ccbluex.liquidbounce.ui.common.UiFontWeight
import net.ccbluex.liquidbounce.ui.common.UiPalette
import net.ccbluex.liquidbounce.ui.common.UiTextEditState
import net.ccbluex.liquidbounce.utils.client.clientIdentifier
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.resources.Identifier
import kotlin.math.*

internal const val WHITE = -1
internal const val INK = -0xeae9e7
internal val MID = 0xbaffffff.toInt()
internal val OFF = 0x86ffffff.toInt()
internal const val WELL = 0x3903060b
internal val MEDIUM = UiFontWeight.MEDIUM
internal fun opacity(color: Int, a: Float): Int = UiPalette.withAlphaFactor(color, a.coerceIn(0f,1f))
internal fun damp(now: Float, to: Float, dt: Float, hz: Float=16f): Float =
    if (abs(now-to)<.001f) to else to + (now-to)*exp(-hz*dt)
internal fun ease(f: Float): Float { val t = 1f - f.coerceIn(0f,1f); return 1f - t*t*t }
internal fun mix(a: Int,b: Int,t: Float) = UiPalette.lerpArgb(a,b,t.coerceIn(0f,1f))
internal typealias Action = (button: Int, x: Float, y: Float) -> Unit

internal class Scroll {
    var y = 0f
    var target = 0f
    var maxY = 0f
    fun step(height: Float, dt: Float) {
        maxY = max(0f,height)
        target = target.coerceIn(0f,maxY)
        y = damp(y.coerceIn(0f,maxY),target,dt,14f)
    }
    fun wheel(amount: Double, unit: Float) { target = (target - amount.toFloat()*unit).coerceIn(0f,maxY) }
    fun reset() { y=0f; target=0f }
}

/** 1 unit = 1 pixel of the 1210 x 678 reference crop. A single inverse transform is used for
 * pointer capture, clipping and drawing across window sizes and changes of Minecraft GUI scale. */
internal class NocturneCanvas {
    private class Hit(val left: Float,val top: Float,val right: Float,val bottom: Float,val action: Action)
    private val hits = ArrayList<Hit>()
    private val icons = HashMap<String, Identifier>()
    private val blend = HashMap<Any, Float>()
    private var texture: TextureSetup? = null
    private var clipX = 0f; private var clipY = 0f
    private var clipR = 0f; private var clipB = 0f
    var shift = false
    var drag: ((Float,Float) -> Unit)? = null
    var up: (() -> Unit)? = null
    var alpha = 1f
    lateinit var ctx: GuiGraphicsExtractor
    var mx = 0f; var my = 0f
    var width=0f; var height=0f
    var ox=0f; var oy=0f; var s=1f
    var dt=0f
    var time = 0f
    fun frame(graphics: GuiGraphicsExtractor,w: Int,h: Int,x: Float,y: Float,step: Float,editor: Boolean,open: Float) {
        ctx=graphics; dt=step.coerceIn(.0001f,.075f); time+=dt; alpha=1f
        val fit = min(w/1218f,h/708f)
        val scale = min(w/1920f,h/1080f) * ModuleClickGui.scaleValue
        s=min(fit,if (editor) min(scale,h/780f) else scale*(.966f + .034f*open)).coerceAtLeast(.02f)
        width=w/s; height=h/s
        ox=if (editor) 0f else ((width-1210f)*.5f+50f).coerceIn(0f,max(0f,width-1210f))
        oy=if (editor) 0f else (height-678f)*.5f+3f
        mx=localX(x); my=localY(y); hits.clear()
        clipX=-ox; clipY=-oy; clipR=width-ox; clipB=height-oy
        texture=null
    }
    fun localX(x: Float) = x/s - ox
    fun localY(y: Float) = y/s - oy
    fun art(name: String): Identifier = icons.getOrPut(name) { clientIdentifier("textures/ui/nocturne/$name.png") }
    fun icon(name: String,x: Float,y: Float,size: Float=21f,col: Int=WHITE) {
        UiDraw.drawIcon(ctx,art(name),x-size*.5f,y-size*.5f,size,size,opacity(col,alpha))
    }
    fun rect(x: Float,y: Float,w: Float,h: Float,col: Int,r: Float=0f,edge: Int=0,bw: Float=1f) {
        if (w<=0f || h<=0f || alpha<.001f) return
        UiDraw.fillBox(ctx,x,y,w,h,opacity(col,alpha),r,opacity(edge,alpha),if (edge!=0) bw else 0f)
    }
    fun dot(x: Float,y: Float,r: Float,col: Int) = rect(x-r,y-r,r*2f,r*2f,col,r)
    fun line(x: Float,y: Float,x2: Float,y2: Float,col: Int,t: Float=1.6f) =
        UiDraw.drawLineSegment(ctx,x,y,x2,y2,t,opacity(col,alpha))
    fun glass(x: Float,y: Float,w: Float,h: Float,r: Float,overlay: Boolean=false) {
        val tex=texture ?: ClickGuiGlassBackdrop.request(ModuleClickGui.glassBlurValue*1.3f,1f).also { texture=it }
        UiDraw.drawSoftShadow(ctx,x,y,w,h,r,if (overlay) 28f else 13f,alpha*if (overlay) .5f else .32f)
        if (tex!=null) {
            val u=(ox+x)/width; val v=1f-(oy+y)/height
            UiDraw.drawRoundedTexture(ctx,tex,x,y,w,h,r,u,v,u+w/width,v-h/height,opacity(WHITE,alpha))
        }
        val tint=when { tex==null -> 0xf2141620.toInt(); overlay -> 0xc60c0e14.toInt(); else -> 0xad07080e.toInt() }
        rect(x,y,w,h,opacity(tint,(ModuleClickGui.glassTintOpacityValue+.68f).coerceIn(.68f,1f)),r,
            if (overlay) 0x28ffffff else 0)
    }
    fun label(text: String, x: Float, cy: Float, size: Float=19f, col: Int=WHITE, maxW: Float=Float.MAX_VALUE,
              weight: UiFontWeight=MEDIUM, align: Float=0f) {
        if (alpha<.003f || text.isEmpty() || maxW<=0f) return
        val str=if (maxW==Float.MAX_VALUE) text else UiDraw.ellipsize(text,maxW,size,weight)
        val dx=if (align==0f) 0f else align*UiDraw.measureText(str,size,weight)
        UiDraw.drawText(ctx,str,x-dx,cy-UiDraw.lineHeight(size,weight)*.5f,size,opacity(col,alpha),weight)
    }
    fun center(str: String,x: Float,y: Float,size: Float=18f,col: Int=WHITE,maxW: Float=Float.MAX_VALUE) =
        label(str,x,y,size,col,maxW,align=.5f)
    fun anim(key: Any,on: Boolean,hz: Float=16f,snap: Boolean=false): Float {
        val to=if(on) 1f else 0f
        val v=damp(blend[key] ?: (if (snap) to else 0f),to,dt,hz);blend[key]=v;return v
    }
    fun inside(x: Float,y: Float,w: Float,h: Float) = mx>=max(x,clipX) && my>=max(y,clipY) &&
        mx<min(x+w,clipR) && my<min(y+h,clipB)
    fun hit(x: Float,y: Float,w: Float,h: Float,act: Action) {
        val l=max(clipX,x);val t=max(clipY,y);val r=min(clipR,x+w);val b=min(clipB,y+h)
        if (r>l && b>t && alpha>.08f) hits.add(Hit(l,t,r,b,act))
    }
    fun dispatch(button: Int,x: Float,y: Float): Boolean {
        for (i in hits.indices.reversed()) {
            val h=hits[i]
            if (x>=h.left && y>=h.top && x<h.right && y<h.bottom) {
                h.action(button,x,y);return true
            }
        }
        return false
    }
    fun release() { up?.invoke(); up=null; drag=null }
    fun clip(x: Float,y: Float,w: Float,h: Float,draw: () -> Unit) {
        val px=clipX;val py=clipY;val pr=clipR;val pb=clipB
        clipX=max(x,px);clipY=max(y,py);clipR=min(pr,x+w);clipB=min(pb,y+h)
        try { if (clipR>clipX && clipB>clipY) UiDraw.withCssScissor(ctx,x,y,w,h) { draw() } }
        finally { clipX=px;clipY=py;clipR=pr;clipB=pb }
    }
    fun field(editor: UiTextEditState,x: Float,y: Float,w: Float,h: Float,size: Float,placeholder: String,
              search: Boolean=false) {
        val pad=if(search) 47f else 22f
        val t=anim(editor,editor.focused || inside(x,y,w,h))
        rect(x,y,w,h,mix(WELL,0x6602060a,t),h*.48f,opacity(0x32ffffff,t))
        if(search) icon("search",x+26f,y+h/2,21f,mix(OFF,WHITE,t))
        UiDraw.drawTextFieldContent(ctx,editor,x+pad,y,w-pad-10f,h,size,opacity(WHITE,alpha),placeholder,
            opacity(OFF,alpha),MEDIUM,0f)
        hit(x,y,w,h) { b,px,_ -> if (b==0) {
            SettingOverlayManager.focusTextInput(editor)
            editor.onMouseDown(px-x-pad,size,MEDIUM,shift)
            drag={ dx,_ -> editor.onMouseDrag(dx-x-pad,size,MEDIUM) };up=editor::onMouseUp
        } }
    }
    fun toggle(x: Float,cy: Float,progress: Float) {
        rect(x,cy-10f,36f,20f,mix(0x44ffffff,WHITE,progress),10f)
        dot(x+10f+16f*progress,cy,6.3f,mix(WHITE,0xff09090c.toInt(),progress))
    }
    fun slider(x: Float,y: Float,w: Float,progress: Float,action: (Float)->Unit) {
        val value=progress.coerceIn(0f,1f)*w
        rect(x,y-1.6f,w,3.2f,0x54ffffff,2f); rect(x,y-1.6f,value,3.2f,WHITE,2f)
        if (inside(x-5f,y-13f,w+10f,26f)) {dot(x+value,y,10f,0x40ffffff);dot(x+value,y,5.5f,WHITE)}
        hit(x-7f,y-13f,w+14f,26f) { b,px,_ -> if (b==0) {
            drag={ dx,_ -> action(((dx-x)/w).coerceIn(0f,1f)) };drag?.invoke(px,y)
        } }
    }
}
