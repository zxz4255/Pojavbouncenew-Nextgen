package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import net.ccbluex.liquidbounce.config.types.BindValue
import net.ccbluex.liquidbounce.config.types.RangedValue
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.ChoiceListValue
import net.ccbluex.liquidbounce.config.types.list.MultiChoiceListValue
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.ui.common.UiDraw
import net.ccbluex.liquidbounce.ui.common.UiLocalization as L
import net.ccbluex.liquidbounce.utils.client.mc
import java.time.LocalTime
import kotlin.math.*

internal class Dashboard {
    companion object {
        private var previous: String?=null
    }
    private val samples=FloatArray(64)
    private var sampleAge=1f
    private var count=0
    private var ping=0
    private var recentAge=.25f
    private var last=ModuleManager.firstOrNull { it.name==previous }
        ?: ModuleManager.firstOrNull { it.name=="Velocity" }
    fun opened(m: ClientModule) { previous=m.name;last=m;recentAge=0f }
    private fun NocturneCanvas.clock(now: LocalTime,x: Float,y: Float) {
        rect(x-24f,y-24f,48f,48f,0,24f,WHITE,3.2f)
        fun hand(f: Float,len: Float,w: Float,c: Int) {
            val theta=f*(PI*2.0).toFloat()
            line(x,y,x+sin(theta)*len,y-cos(theta)*len,c,w)
        }
        hand((now.hour+now.minute/60f)/12f,11.5f,3.1f,WHITE)
        hand((now.minute+now.second/60f)/60f,16.5f,2.8f,WHITE)
        hand((now.second+now.nano/1e9f)/60f,18f,1f,OFF)
        dot(x,y,2f,WHITE)
    }
    private fun NocturneCanvas.history(x: Float,y: Float) {
        sampleAge+=dt
        if (sampleAge>=.2f) {
            sampleAge%=.2f
            ping=mc.player?.let { mc.connection?.getPlayerInfo(it.uuid)?.latency }?.coerceAtLeast(0) ?: 0
            samples.copyInto(samples,0,1,samples.size)
            samples[samples.lastIndex]=ping.toFloat();count=min(count+1,samples.size)
        }
        rect(x,y,175f,76f,0x10000000,16f,0x4affffff,1.2f)
        for(i in 1..10) line(x+16.25f*i,y+1.5f,x+16.25f*i,y+74.5f,0x39ffffff,1f)
        for(i in 1..4) line(x+.5f,y+16.4f*i,x+174.5f,y+16.4f*i,0x39ffffff,1f)
        val maxPing=max(51f,samples.maxOrNull()?.times(1.24f) ?: 0f)
        val start=max(1,samples.size-count)
        var py=y+69f-samples[start-1]*61f/maxPing
        for (i in start until samples.size) {
            val px=x+7f+2.55f*i
            val hy=y+69f-samples[i]*61f/maxPing
            rect(px-2.55f,hy,2.7f,(y+73f-hy).coerceAtLeast(1f),0x232364d2)
            line(px-2.55f,py,px,hy,0x382877ff,6f);line(px-2.55f,py,px,hy,0xff3989f7.toInt(),1.65f);py=hy
        }
        dot(x+167.6f,py,5.2f,0x643590ff);dot(x+167.6f,py,2f,0xff75baff.toInt())
        center("$ping ms",x+87.5f,y,17f)
    }
    private fun NocturneCanvas.recentCard(y: Float,open: (ClientModule,Float,Float)->Unit) {
        rect(605f,y,343f,188f,WELL,32f)
        label(L.text("Last Time You Opened:","上次打开："),627f,y+36f,22f)
        val m=last ?: return
        recentAge+=dt
        val base=alpha;val p=ease(recentAge/.21f);alpha*=p
        val prevY=y+72f+14f*(1f-p)
        label(L.moduleName(m.name),627f,prevY,16.5f,WHITE,284f)
        var index=0
        for (v in m.inner) {
            if(v is BindValue || v.notAnOption || !v.visibleCondition.asBoolean || v.name=="Hidden") continue
            if (index>=3) break
            val cy=prevY+29f+26.4f*index++
            val tx=if(v is ToggleableValueGroup || v.get() is Boolean) 751f else 729f
            label(v.labelText(),627f,cy,16.2f,WHITE,tx-631f)
            val status=when {
                v is MultiChoiceListValue<*> -> {
                    val n=min(14,v.choices.size)
                    repeat(n) { k -> rect(740f+9.5f*k,cy-7f,12f,14f,if(k<v.get().size) WHITE else 0x39ffffff,4f) };v.summary()
                }
                v is ModeValueGroup<*> -> {
                    label(v.summary(),tx,cy,16.5f,WHITE,150f);"${v.modes.indexOfFirst { it===v.activeMode }+1}/${v.modes.size}"
                }
                v is ChoiceListValue<*> -> {
                    label(v.summary(),tx,cy,16.5f,WHITE,150f);"${v.choices.indexOfFirst { it==v.get() }+1}/${v.choices.size}"
                }
                v is RangedValue<*> && v.get() is Number -> {
                    rect(tx,cy-1.6f,144f,3.2f,0x4affffff,2f);rect(tx,cy-1.6f,144f*v.ratio(),3.2f,WHITE,2f);v.summary()
                }
                v is ToggleableValueGroup || v.get() is Boolean -> {
                    val state=if(v is ToggleableValueGroup) v.enabled else v.get()==true
                    toggle(tx,cy,anim("summary${v.name}",state,18f,true));v.summary()
                }
                else -> {label(v.summary(),tx,cy,16f,MID,179f);""}
            }
            label(status,884f,cy,16f,if (status.contains('/')) MID else WHITE,57f)
        }
        alpha=base
        hit(605f,y,343f,188f) { b,px,py -> if(b==0 || b==1) open(m,px,py) }
    }
    fun draw(ui: NocturneCanvas,inset: Float,open: (ClientModule,Float,Float)->Unit) = with(ui) {
        val y=73f+inset
        rect(245f,y,339f,188f,WELL,32f)
        val now=LocalTime.now()
        val greeting=when(now.hour) {
            in 5..11 -> L.text("Good Morning","早上好")
            in 12..17 -> L.text("Good Afternoon","下午好")
            in 18..21 -> L.text("Good Evening","晚上好")
            else -> L.text("Good Night","晚安")
        }
        label("$greeting, ${mc.user.name}.",267f,y+36f,22f,WHITE,308f)
        val hm="${(now.hour+11)%12+1}:${now.minute.toString().padStart(2,'0')}"
        label(hm,267f,y+69f,19.5f)
        label(if(now.hour<12) "AM" else "PM",270f+UiDraw.measureText(hm,19.5f,MEDIUM),y+70f,15f,MID)
        val address=mc.currentServer?.ip ?: if (mc.isLocalServer) "Local" else "Offline"
        label(address,380f,y+69f,18.5f,WHITE,118f)
        label("SERVER",min(501f,384f+UiDraw.measureText(address,18.5f,MEDIUM)),y+70f,15f,MID)
        clock(now,305f,y+130f);history(380f,y+93f)
        recentCard(y,open)
        rect(970f,y,168f,188f,0x32244153,30f)
        UiDraw.drawRoundedTexture(ctx,art("tree"),970f,y,168f,188f,30f,argb=opacity(WHITE,alpha),pixelated=false)
        center(L.text("A Tree","一棵树"),1054f,y+151f,22f)
    }
}
