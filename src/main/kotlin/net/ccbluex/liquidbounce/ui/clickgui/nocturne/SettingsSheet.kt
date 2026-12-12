package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import net.ccbluex.liquidbounce.config.types.*
import net.ccbluex.liquidbounce.config.types.group.*
import net.ccbluex.liquidbounce.config.types.list.ChoiceListValue
import net.ccbluex.liquidbounce.config.types.list.MultiChoiceListValue
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.ui.clickgui.setting.SettingOverlayManager as Overlay
import net.ccbluex.liquidbounce.ui.clickgui.setting.SettingRenderer
import net.ccbluex.liquidbounce.ui.common.UiDraw
import net.ccbluex.liquidbounce.ui.common.UiLocalization as L
import net.ccbluex.liquidbounce.ui.common.UiTextUtils
import net.ccbluex.liquidbounce.ui.hud.HudComponent
import net.ccbluex.liquidbounce.ui.hud.HudComponentManager
import java.util.IdentityHashMap
import kotlin.math.*

internal fun Value<*>.ratio(): Float {
    if (this !is RangedValue<*>) return 0f
    val lo=(range.start as? Number)?.toFloat() ?: return 0f
    val hi=(range.endInclusive as? Number)?.toFloat() ?: return 0f
    val n=(get() as? Number)?.toFloat() ?: return 0f
    return ((n-lo)/max(.000001f,hi-lo)).coerceIn(0f,1f)
}

internal fun Value<*>.summary(): String = when(this) {
    is ChoiceListValue<*> -> L.displayName(get().tag)
    is ModeValueGroup<*> -> L.displayName(activeMode.name)
    is MultiChoiceListValue<*> -> "${get().size}/${choices.size}"
    is ToggleableValueGroup -> if (enabled) "ON" else "OFF"
    is ValueGroup -> "${inner.size}"
    is BindValue -> UiTextUtils.formatInputBind(get())
    else -> when (val v=get()) { is Boolean -> if (v) "ON" else "OFF";else -> v.toString() }
}

internal fun Value<*>.labelText() = if (L.isChinese) L.displayName(name) else UiTextUtils.convertToSpacedString(name)

/** Operates on the original Value instances. There is no second mirror of the user's config.
 * More unusual controls (gradients, curves, registry pickers, vector editors, ordered
 * lists, ...) use the existing native editors so no type or input method becomes inaccessible. */
internal class SettingsSheet(private val ui: NocturneCanvas, private val dismiss: ()->Unit) {
    private val scroll = Scroll()
    private val collapsed = HashSet<Value<*>>()
    private val track = IdentityHashMap<Value<*>,Float>()
    private val rows=ArrayList<Row>()
    private class Row(val value: Value<*>, val depth: Int, val h: Float, val builtin: Boolean)
    var subject: ValueGroup?=null
        private set
    private var title="";private var sub=""
    private var anchorX=0f; private var anchorY=0f
    private var x=0f;private var y=0f;private var h=0f
    private var opening=0f; private var moved=false
    private var content=0f
    private var lastSource: SettingSource?=null
    private class SettingSource(val value: Value<*>,val top: Float,val bottom: Float)
    private var dragStartY=0f; private var dragStartScroll=0f
    private var touchScroll=false
    private val w=337f
    private val inner=289f
    val active get()=subject!=null
    fun show(value: ValueGroup, name: String, detail: String, px: Float, py: Float) {
        Overlay.resetAll();subject=value;title=name;sub=detail
        anchorX=px;anchorY=py;opening=0f;moved=false;scroll.reset();collapsed.clear();track.clear()
        SettingRenderer.prepareForOpen()
    }
    fun close() {
        if (!active) return
        Overlay.clearTextInputFocus(commit=true);Overlay.resetAll();ui.release()
        subject=null;touchScroll=false;dismiss()
    }
    fun contains(px: Float,py: Float)=active && px in x..x+w && py in y..y+h
    fun wheel(px: Float,py: Float,delta: Double) {
        val last=lastSource
        if (last!=null && py in last.top..last.bottom && SettingRenderer.nodeFor(last.value).mouseScrolled(px,py,delta)) return
        scroll.wheel(delta,51f)
    }
    private fun countChips(value: MultiChoiceListValue<*>,width: Float): Int {
        var u=0f;var n=1
        for (c in value.choices) {
            val cw=min(width,UiDraw.measureText(L.displayName(c.tag),16f,MEDIUM)+26f)
            if (u>0f && u+cw>width) { n++;u=0f };u+=cw+7f
        }
        return n
    }
    private fun options(value: Value<*>): List<String>? = when(value) {
        is ChoiceListValue<*> -> value.choices.map { it.tag }
        is ModeValueGroup<*> -> value.modes.map { it.name }
        else -> null
    }
    private fun pillWidth(s: String)=UiDraw.measureText(L.displayName(s),16f,MEDIUM)+22f
    private fun combinedWidth(opts: List<String>): Float { var sum=6f;for (opt in opts) sum+=pillWidth(opt);return sum }
    private fun available(depth: Int)=inner-10f*min(depth,5)
    private fun add(group: ValueGroup,depth: Int) {
        if (depth>16) return
        val limit=available(depth)
        for (v in group.inner) {
            if (v.notAnOption || !v.visibleCondition.asBoolean ||
                (group is ToggleableValueGroup && v===group.enabledValue) ||
                (group is HudComponent && v===group.alignment) || (group is ClientModule && v.name=="Hidden")) continue
            var builtin=false
            val rh=when {
                v is BindValue -> { SettingRenderer.nodeFor(v).stepAnimations(ui.dt);44f }
                v.valueType==ValueType.BOOLEAN -> 42f
                v.valueType==ValueType.INT || v.valueType==ValueType.FLOAT -> 57f
                v is MultiChoiceListValue<*> && !v.isOrderSensitive -> 36f+countChips(v,limit)*36f
                v is ChoiceListValue<*> || v is ModeValueGroup<*> -> {
                    val choices=options(v).orEmpty();val all=combinedWidth(choices)
                    if (choices.size in 2..4 && all<limit && all+UiDraw.measureText(v.labelText(),18f,MEDIUM)>limit-16f) 74f else 42f
                }
                v is ToggleableValueGroup || v is ValueGroup -> 42f
                else -> {
                    builtin=true
                    val node=SettingRenderer.nodeFor(v)
                    node.stepAnimations(ui.dt);node.measureHeight(limit)+6f
                }
            }
            rows.add(Row(v,depth,rh,builtin));content+=rh
            when (v) {
                is ModeValueGroup<*> -> {
                    add(v,depth+1)
                    if (v.activeMode !in v.inner) add(v.activeMode,depth+1)
                }
                is ToggleableValueGroup -> if (v.enabled && v !in collapsed) add(v,depth+1)
                is ValueGroup -> if (v in collapsed) add(v,depth+1)
            }
        }
    }
    private fun sync() {
        val g=subject ?: return
        content=0f;rows.clear();add(g,0)
        val hud=g is HudComponent
        val maxH=if(hud) min(ui.height-56f,990f) else 572f
        h=min(maxH,max(165f,content+113f))
        if (!moved) {
            if (hud) {
                val c=g as HudComponent
                val scale=ui.s*HudComponentManager.WEB_HUD_BASE_SCALE
                val prefer=c.lastHudX/scale-12f-w
                x=if (prefer>9f) prefer else (c.lastHudX+c.lastWidth)/scale+12f
                y=if (h>=maxH-1f) (ui.height-h)/2f else (c.lastHudY/scale-10f)
            } else {
                x=if (anchorX+w>1150f) anchorX-w-13f else anchorX
                y=min(626f-h,anchorY-10f)
            }
        }
        val left=if(hud) 10f else 44f; val top=if(hud) 12f else 52f
        val right=if(hud) ui.width-10f else 1158f;val bottom=if(hud) ui.height-12f else 626f
        x=x.coerceIn(left,max(left,right-w));y=y.coerceIn(top,max(top,bottom-h))
        scroll.step(content+113f-h,ui.dt)
    }
    fun render() {
        val g=subject ?: return
        sync();lastSource=null
        opening=min(1f,opening+ui.dt/.26f)
        with(ui) {
            val px=x;val py=y;val ph=h
            val a=alpha; alpha*=ease(opening*1.8f)
            // Catch a click outside the sheet instead of activating an obscured module.
            hit(-ox,-oy,width,height) { _,_,_ -> close() }
            hit(px,py,w,ph) { _,_,_ -> }
            glass(px,py,w,ph,30f,true)
            val tx=px+24f
            label(title,tx,py+34f,22.5f,WHITE,230f)
            clip(tx,py+49f,256f,26f) { label(sub,tx,py+61f,16f,MID) }
            rect(tx,py+84f,inner,1f,0x2affffff)
            hit(px,py,w-55f,84f) { b,mx,my ->
                if (b==0) {
                    val dx=mx-px;val dy=my-py
                    drag={ fx,fy -> moved=true;x=fx-dx;y=fy-dy }
                } else if(b==1 && g is ClientModule) g.hidden=!g.hidden
            }
            if(g is HudComponent) {
                icon("trash",px+w-69f,py+34f,19f,if (inside(px+w-84f,py+19f,30f,30f)) WHITE else OFF)
                hit(px+w-84f,py+19f,30f,30f) { b,_,_ -> if(b==0) { HudComponentManager.removeOrDisableComponent(g);close() } }
            }
            icon("close",px+w-35f,py+34f,20f,if (inside(px+w-56f,py+10f,43f,46f)) WHITE else OFF)
            hit(px+w-56f,py+10f,43f,46f) { _,_,_ -> close() }
            val baseY=py+96f;val visible=ph-113f
            if (rows.isEmpty()) label(L.text("No options","没有可用设置"),tx,baseY+20f,17f,OFF)
            clip(px+8f,py+87f,w-16f,ph-101f) {
                var top=baseY-scroll.y
                for ((index,row) in rows.withIndex()) {
                    if (top>=baseY+visible+4f) break
                    if (top+row.h>=baseY-6f) {
                        val before=alpha
                        val fadeIn=ease((opening-index.coerceAtMost(13)*.036f)*2.05f)
                        val lower=if (scroll.y+1<scroll.maxY) ((baseY+visible-top)/124f).coerceIn(.16f,1f) else 1f
                        val upper=if (scroll.y>1f) ((top+row.h-baseY)/42f).coerceIn(.18f,1f) else 1f
                        alpha*=fadeIn*min(lower,upper)
                        val rw=available(row.depth)
                        renderRow(row,tx+inner-rw,top+(1f-fadeIn)*11f,rw)
                        alpha=before
                    }
                    top+=row.h
                }
            }
            if (scroll.maxY>.5f) {
                val thumb=max(26f,visible*visible/content)
                val travel=max(1f,visible-thumb)
                val offset=scroll.y/scroll.maxY*travel
                rect(px+w-8f,baseY+offset,3f,thumb,0x61ffffff,2f)
                hit(px+w-18f,baseY,18f,visible) { b,_,my -> if(b==0) {
                    val ad=(my-baseY-offset).coerceIn(0f,thumb)
                    drag={ _,q -> scroll.target=((q-baseY-ad)/travel).coerceIn(0f,1f)*scroll.maxY;scroll.y=scroll.target }
                } }
            }
            alpha=a
        }
    }
    fun prepareTouch(px: Float,py: Float) {
        touchScroll=scroll.maxY>.5f && py>y+85f && contains(px,py)
        dragStartY=py;dragStartScroll=scroll.y
    }
    fun dragScroll(py: Float): Boolean {
        if (!touchScroll) return false
        scroll.target=(dragStartScroll+dragStartY-py).coerceIn(0f,scroll.maxY);scroll.y=scroll.target;return true
    }
    @Suppress("UNCHECKED_CAST")
    private fun renderRow(row: Row,l: Float,t: Float,rw: Float) = with(ui) {
        val v=row.value; val cy=t+21f;val right=l+rw
        val title=v.labelText()
        when {
            row.builtin -> {
                val node=SettingRenderer.nodeFor(v)
                node.render(ctx,l,t+3f,rw,mx,my,dt,width)
                if (inside(l,t,rw,row.h)) lastSource=SettingSource(v,t,t+row.h)
                hit(l,t,rw,row.h) { b,px,py -> if(node.mouseClicked(px,py,b,shift)) {
                    drag={ dx,dy -> node.mouseDragged(dx,dy,b) };up={ node.mouseReleased(mx,my,b) }
                } }
            }
            v is BindValue -> {
                val node=SettingRenderer.nodeFor(v)
                val listening=Overlay.activeKeyCapture===node
                val display=if (listening) "..." else v.summary()
                val tw=min(rw*.6f,UiDraw.measureText(display,16f,MEDIUM)+23f)
                icon("keyboard",l+10f,cy,21f,MID)
                label(L.text("Keybind","快捷键"),l+29f,cy,18f)
                rect(right-tw,cy-15f,tw,30f,if (listening) WHITE else 0x4a000000,15f)
                center(display,right-tw*.5f,cy,16f,if (listening) INK else WHITE,tw-12f)
                hit(l,t,rw,row.h) { b,_,_ ->
                    if(b==1) {
                        val bind=v.get();val kinds=bind.action.javaClass.enumConstants
                        if (kinds!=null) v.set(bind.copy(action=kinds[(bind.action.ordinal+1)%kinds.size]))
                    } else {
                        node.lastX=l;node.lastY=t;node.lastWidth=rw;node.lastHeight=row.h
                        node.mouseClicked(l+8f,t+20f,0,shift)
                    }
                }
            }
            v.valueType==ValueType.BOOLEAN || v is ToggleableValueGroup -> {
                val on=if (v is ToggleableValueGroup) v.enabled else v.get()==true
                val progress=anim(v,on,18f,true)
                label(title,l,cy,18f,mix(OFF,WHITE,progress),rw-59f)
                toggle(right-36f,cy,progress)
                if (v is ToggleableValueGroup && v.enabled && v.inner.size>1) icon(if (v in collapsed) "chevron" else "arrow",right-50f,cy,15f,OFF)
                hit(l,t,rw,42f) { b,px,_ ->
                    if(v is ToggleableValueGroup) {
                        if (b==1 || (v.enabled && px in (right-66f)..(right-38f))) {
                            if(!collapsed.add(v)) collapsed.remove(v)
                        } else v.enabled=!v.enabled
                    } else (v as Value<Boolean>).set(!on)
                }
            }
            v is RangedValue<*> && (v.valueType==ValueType.INT || v.valueType==ValueType.FLOAT) -> {
                val n=v.summary(); val ratio=v.ratio()
                val pct=damp(track[v] ?: ratio,ratio,dt,if(drag!=null) 55f else 23f);track[v]=pct
                label(title,l,t+16f,18f,WHITE,rw-66f);label(n,right,t+16f,18f,MID,85f,align=1f)
                slider(l+2f,t+42f,rw-4f,pct) { p ->
                    val lo=(v.range.start as Number).toDouble();val hi=(v.range.endInclusive as Number).toDouble()
                    val num=(lo+p*(hi-lo)).coerceIn(lo,hi)
                    when (v.get()) {
                        is Int -> (v as Value<Int>).set(num.roundToInt())
                        is Long -> (v as Value<Long>).set(num.roundToLong())
                        is Float -> (v as Value<Float>).set((round(num*100)/100.0).coerceIn(lo,hi).toFloat())
                        is Double -> (v as Value<Double>).set(num)
                    }
                }
                hit(l,t,rw,27f) { b,_,_ -> if(b==1) v.restore() }
            }
            v is MultiChoiceListValue<*> -> {
                val choices=v as MultiChoiceListValue<Tagged>
                label(title,l,t+16f,18f,WHITE,rw-75f)
                label(v.summary(),right,t+13f,16.5f,OFF,align=1f)
                var px=l; var py=t+34f
                for (opt in choices.choices) {
                    val name=L.displayName(opt.tag);val cw=min(rw,UiDraw.measureText(name,16f,MEDIUM)+26f)
                    if(px>l && px+cw>right) { px=l;py+=36f }
                    val on=opt in choices.get();val hot=inside(px,py,cw,30f)
                    val f=anim(v to opt,on,21f,true)
                    rect(px,py,cw,30f,mix(if(hot) 0x4affffff else WELL,WHITE,f),15f,0x32ffffff)
                    center(name,px+cw*.5f,py+15f,16f,mix(if(hot) WHITE else OFF,INK,f),cw-10f)
                    hit(px,py,cw,30f) { b,_,_ -> if (b==0) choices.toggle(opt) }
                    px+=cw+7f
                }
            }
            v is ChoiceListValue<*> || v is ModeValueGroup<*> -> {
                val opts=options(v).orEmpty()
                val present=if (v is ModeValueGroup<*>) v.activeMode.name else (v as ChoiceListValue<*>).get().tag
                val all=combinedWidth(opts)
                if(all<rw && opts.size in 2..4) {
                    val y1=if(row.h>50f) t+51f else cy
                    label(title,l,cy,18f,WHITE,if (row.h>50f) rw else rw-all-7f)
                    var x1=right-all+3f
                    rect(x1-3f,y1-15f,all,30f,WELL,15f)
                    for (opt in opts) {
                        val cw=pillWidth(opt)
                        val progress=anim(v to opt,present==opt,21f,true)
                        rect(x1,y1-12f,cw,24f,opacity(WHITE,progress),12f)
                        center(L.displayName(opt),x1+cw*.5f,y1,16f,mix(if(inside(x1,y1-15f,cw,30f)) WHITE else OFF,INK,progress))
                        hit(x1,y1-15f,cw,30f) { b,_,_ -> if(b==0) v.setByString(opt) };x1+=cw
                    }
                } else {
                    label(title,l,cy,18f,WHITE,rw*.51f)
                    label(L.displayName(present),right-24f,cy,16.5f,MID,rw*.43f-10f,align=1f);icon("arrow",right-8f,cy,17f,OFF)
                    Overlay.updateDropdownAnchor(v,l+rw-184f,cy+14f,184f,present)
                    hit(l,t,rw,42f) { b,_,_ -> if (b==0) Overlay.toggleDropdown(v,l+rw-184f,cy+14f,184f,opts,present) { v.setByString(it) } }
                }
            }
            v is ValueGroup -> {
                label(title,l,cy,18f,WHITE,rw-35f)
                icon(if (v in collapsed) "arrow" else "chevron",right-10f,cy,19f,MID)
                hit(l,t,rw,42f) { _,_,_ -> if (!collapsed.add(v)) collapsed.remove(v) }
            }
        }
    }
}
