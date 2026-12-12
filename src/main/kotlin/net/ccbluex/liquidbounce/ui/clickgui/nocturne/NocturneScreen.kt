package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.features.global.GlobalManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleClickGui
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.ui.clickgui.HudEditorTabView
import net.ccbluex.liquidbounce.ui.clickgui.TabbedClickGuiScreen
import net.ccbluex.liquidbounce.ui.clickgui.setting.SettingOverlayManager as Overlay
import net.ccbluex.liquidbounce.ui.common.*
import net.ccbluex.liquidbounce.ui.common.UiLocalization as L
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import kotlin.math.*

/** Native, reference-crop layout. Old panel styles remain independently selectable. */
internal class NocturneScreen(private val screen: TabbedClickGuiScreen,private val hud: HudEditorTabView) {
    private enum class Page { MODULES, HUD, CONFIGS, COSMETICS, MUSIC }
    private companion object {
        var remembered="Player"
        val railIcons=listOf("combat","movement","player","render","world","hud","configs","cosmetics","music")
        val railY=floatArrayOf(159f,203f,246f,290f,334f,394f,441f,488f,535f)
    }
    private val ui=NocturneCanvas()
    private val cards=Dashboard()
    private val settings=SettingsSheet(ui) { if(editor) hud.dismissSheet() }
    private val configs=Profiles()
    private val music=MusicPage()
    private val categories=(listOf(ModuleCategories.COMBAT,ModuleCategories.MOVEMENT,ModuleCategories.PLAYER,
        ModuleCategories.RENDER,ModuleCategories.WORLD)+ModuleCategories.entries).distinct()
    private var category=categories.indexOfFirst { it.tag==remembered }.coerceAtLeast(0)
    private var first=max(0,category-4)
    private var page=Page.MODULES
    private val editor get()=page==Page.HUD
    private val bar=UiTextEditState(maxLength=128,onChanged={
        if (page!=Page.MODULES) show(Page.MODULES,keepFocus=true)
        listAge=0f;offset.reset();listKey=null;match=0
    })
    private val offset=Scroll()
    private var moduleList=emptyList<ClientModule>()
    private var listKey: String?=null
    private var match=0
    private var age=0f;private var pageAge=0f;private var listAge=0f
    private var closeTime=0L
    private var initialized=false
    private var pressY=0f;private var scrollStart=0f;private var pressed=false
    private var useHudInput=false
    private var railHold=0f
    fun initialize() {
        if (initialized) return
        initialized=true;hud.separateSheet=true
        ModuleHud.hudEditorSelected=false
        Overlay.resetAll()
        if (ModuleClickGui.searchBarAutoFocusValue) Overlay.focusTextInput(bar)
    }
    fun tick() {
        if(closeTime>0L && System.nanoTime()-closeTime>=150_000_000L && mc.gui.screen()===screen) screen.onClose()
    }
    fun close() {
        settings.close();ui.release();music.close();ModuleHud.hudEditorSelected=false
        ConfigSystem.store(GlobalManager)
    }
    private fun show(to: Page,keepFocus: Boolean=false) {
        if (page==Page.MUSIC && to!=page) music.close()
        if (!keepFocus) Overlay.resetAll()
        settings.close(); ui.release()
        if(page!=to) pageAge=0f
        page=to;offset.reset();listAge=0f;match=0;listKey=null
        ModuleHud.hudEditorSelected=editor
        if(editor) hud.dismissSheet()
        if(to==Page.CONFIGS) configs.scan()
        if(to==Page.MUSIC) music.open()
    }
    private fun switch(index: Int) {
        bar.forceText("")
        if(index<5) {
            category=(first+index).coerceAtMost(categories.lastIndex)
            remembered=categories[category].tag
            show(Page.MODULES)
        } else show(Page.entries[index-4])
    }
    private fun edit(m: ClientModule,px: Float,py: Float) {
        cards.opened(m)
        val detail=runCatching {m.description.get()}.getOrNull()?.takeIf { it.isNotBlank() && !it.startsWith("liquidbounce.") }
            ?: L.categoryName(m.category.tag)
        settings.show(m,L.moduleName(m.name),detail,px,py)
    }
    private fun NocturneCanvas.rail() {
        val name=mc.user.name
        label(name,126f,84f,19f,WHITE,120f);label(name,126f,106f,16f,MID,120f)
        hit(64f,64f,175f,62f) { b,_,_ -> when (b) {
            0 -> edit(ModuleClickGui,241f,104f)
            1 -> settings.show(GlobalManager,L.text("Settings","全局设置"),"LiquidBounce",242f,74f)
            2 -> { L.toggleChineseMode();listKey=null }
        } }
        val pages=listOf(L.text("Hud Editor","HUD 编辑器"),L.text("Configs","配置"),L.text("Cosmetics","饰品"),L.text("Musics","音乐"))
        for(i in 0..8) {
            val cy=railY[i];val selected=if (i<5) page==Page.MODULES && i+first==category else page.ordinal==i-4
            val text=if(i<5) L.categoryName(categories[i+first].tag) else pages[i-5]
            val icon=if(i<5 && first>0) when(i+first) { in 0..4 -> railIcons[i+first];else -> "dots" } else railIcons[i]
            val hot=inside(60f,cy-21f,157f,42f)
            val t=anim("rail$i",hot || selected,17f)
            rect(60f,cy-21f,149f,42f,opacity(0x38000205,t),20f)
            icon(icon,86.5f,cy,21f)
            label(text,107.5f+if (hot) 2f*t else 0f,cy,19.3f,WHITE,125f)
            hit(60f,cy-21f,157f,42f) { b,_,_ ->
                if (b==0) switch(i)
                else if (i<5) first=if(first==0) categories.size-5 else 0
            }
        }
        line(78f,364.5f,203f,364.5f,MID,1.2f)
        railHold=damp(railHold,if(inside(58f,139f,170f,215f)||first>0) 1f else 0f,dt)
        if (categories.size>5) {
            val y=139f+first*211f/categories.size
            rect(222f,y,2.2f,211f*5f/categories.size,opacity(0x45ffffff,railHold),2f)
            hit(216f,139f,19f,215f) { _,_,py ->
                drag={ _,v -> first=(((v-139f)/215f)*categories.size-2.5f).roundToInt().coerceIn(0,categories.size-5) };drag?.invoke(0f,py)
            }
        }
        field(bar,60f,565f,143f,48f,19f,L.text("Search","搜索"),true)
    }
    private fun list() {
        val query=bar.text.trim()
        val key="$query:$category:${L.isChinese}:${ModuleManager.size}"
        if (listKey!=key) {
            listKey=key
            moduleList=ModuleManager.filter { m ->
                if (query.isEmpty()) m.category==categories[category] else L.matchesQuery(query,m.name) ||
                    m.aliases.any { it.contains(query,true) } || m.name.filter { it.isUpperCase() }.startsWith(query,true)
            }.sortedBy { it.name.lowercase() }
            match=0
        }
    }
    private fun NocturneCanvas.modules(inset: Float) {
        cards.draw(this,inset,::edit)
        list()
        val total=(moduleList.size+2)/3
        offset.step((total*49f)-324f,dt)
        val head=301.5f+inset
        val controls=match
        clip(240f,285f,909f,341f) {
            if(moduleList.isEmpty()) label(L.text("No matches","无匹配结果"),268f,327f,18f,MID)
            for(j in moduleList.indices) {
                val row=j/3; val col=j%3
                val delay=min(j,11)*.016f;val reveal=ease((listAge-delay)/.267f)
                if(reveal<=.001f) continue
                val top=head+row*49f-offset.y+(1f-reveal)*24f
                if (top+48f<285f || top>=627f) continue
                val m=moduleList[j];val left=245f+314f*col;val cy=top+24.5f
                val old=alpha;alpha*=reveal
                val hover=inside(left,top,271f,48f) || (bar.text.isNotEmpty() && bar.focused && controls==j)
                val f=anim(m,hover,16f)
                val state=anim(m.enabledValue,m.enabled,17f,true)
                val color=mix(OFF,WHITE,max(state,f*.77f))
                rect(left,top+2f,271f,44f,opacity(0x28000000,f),18f)
                dot(left+13f,cy,2.3f+f*.5f,color)
                label(L.moduleName(m.name),left+40f+f*2f,cy,22f,color,179f)
                val bx=left+223f
                val ph=1f-abs(state*2f-1f)
                label(if (m.notActivatable) "···" else if (state>.5f) "ON" else "OFF",bx,cy+ph*4f,19.5f,
                    opacity(color,1f-ph*.6f))
                hit(left,top,271f,48f) { b,x,y ->
                    if (b==1 || m.notActivatable || m===ModuleClickGui || shift) edit(m,x+4f,y)
                    else if(b==0) m.enabled=!m.enabled
                    else if(b==2) m.hidden=!m.hidden
                }
                alpha=old
            }
        }
        if (offset.maxY>0f) {
            val len=324f*324f/(offset.maxY+324f)
            rect(1155f,299f+(324f-len)*offset.y/offset.maxY,2.2f,len,0x36ffffff,1.1f)
        }
    }
    fun render(ctx: GuiGraphicsExtractor,w: Int,h: Int,x: Float,y: Float,partial: Float,dt: Float,shift: Boolean) {
        val step=dt.coerceIn(.0001f,.08f);age+=step;pageAge+=step;listAge+=step
        val out=if(closeTime==0L) 1f else (1f-(System.nanoTime()-closeTime)/150_000_000f).coerceIn(0f,1f)
        val open=ease(age/.23f)*ease(out)
        ModuleHud.hudEditorSelected=editor
        UiTooltipManager.beginFrame()
        ui.frame(ctx,w,h,x,y,step,editor,open);ui.shift=shift
        if (editor) {
            UiDraw.currentCanvasScale=1f
            hud.render(ctx,partial,x,y,step,shift)
            val v=hud.sheetComponent
            if(v!=null && settings.subject!==v) settings.show(v,L.hudName(v.name),L.text("HUD widget","HUD 组件"),ui.mx,ui.my)
        } else {
            UiDraw.fillBox(ctx,0f,0f,w.toFloat(),h.toFloat(),opacity(0x48020408,open))
        }
        ctx.pose().pushMatrix()
        try {
            UiDraw.currentCanvasScale=ui.s
            ctx.pose().scale(ui.s,ui.s);ctx.pose().translate(ui.ox,ui.oy)
            with(ui) {
                alpha=open
                if (editor) {
                    rect(24f,36f,46f,46f,0x62101016,23f,0x36ffffff)
                    icon("back",47f,59f,23f)
                    hit(17f,29f,60f,60f) { _,_,_ -> show(Page.MODULES) }
                } else {
                    glass(28f,36.5f,1148f,606f,48f)
                    rail()
                    val visible=ease((pageAge-.032f)/.30f)
                    val inset=(1f-visible)*38f
                    alpha=open*visible
                    if (visible>.007f) when(page) {
                        Page.MODULES -> modules(inset)
                        Page.CONFIGS -> configs.draw(this,offset,inset)
                        Page.COSMETICS -> Gallery.render(this,offset,inset)
                        Page.MUSIC -> music.draw(this,offset,inset)
                        else -> Unit
                    }
                }
                alpha=open;settings.render()
                Overlay.renderDropdownOverlay(ctx,mx,my,width-ox,height-oy,step)
                UiTooltipManager.render(ctx)
            }
        } finally { ctx.pose().popMatrix();UiDraw.currentCanvasScale=1f }
    }
    fun click(e: MouseButtonEvent): Boolean {
        val b=e.button(); val gx=e.x().toFloat();val gy=e.y().toFloat()
        if (closeTime>0L || Overlay.handleMouseCapture(b)) return true
        val x=ui.localX(gx); val y=ui.localY(gy);ui.shift=e.hasShiftDown()
        if(Overlay.mouseClickedDropdown(x,y,b,ui.height-ui.oy)) return true
        Overlay.clearTextInputFocus(commit=true,screen=screen)
        ui.release();useHudInput=false
        settings.prepareTouch(x,y)
        pressY=y;scrollStart=offset.y;pressed=b==0 && !settings.active && x>238f
        if(ui.dispatch(b,x,y)) return true
        if(editor) {
            useHudInput=true
            return hud.mouseClicked(gx,gy,b,ui.shift)
        }
        return true
    }
    fun drag(e: MouseButtonEvent): Boolean {
        val gx=e.x().toFloat();val gy=e.y().toFloat()
        val x=ui.localX(gx);val y=ui.localY(gy)
        ui.drag?.let { it(x,y);return true }
        if(settings.dragScroll(y)) return true
        if(useHudInput && editor) return hud.mouseDragged(gx,gy,e.button(),e.hasShiftDown())
        if(pressed && !editor && !settings.active) {
            offset.target=(scrollStart+pressY-y).coerceIn(0f,offset.maxY);offset.y=offset.target
        }
        return true
    }
    fun release(e: MouseButtonEvent): Boolean {
        ui.release();pressed=false
        if(useHudInput && editor) hud.mouseReleased(e.x().toFloat(),e.y().toFloat(),e.button())
        useHudInput=false;return true
    }
    fun wheel(gx: Float,gy: Float,amount: Double): Boolean {
        val x=ui.localX(gx);val y=ui.localY(gy)
        if(Overlay.mouseScrolledDropdown(x,y,amount,ui.height-ui.oy)) return true
        if(settings.active) { settings.wheel(x,y,amount);return true }
        if(editor) return hud.mouseScrolled(gx,gy,amount)
        if (x in 48f..234f && y in 117f..361f) {
            first=(first-amount.sign.toInt()).coerceIn(0,categories.size-5);return true
        }
        offset.wheel(amount,when(page) { Page.COSMETICS -> 128f;Page.MUSIC -> 84f;else -> 56f });return true
    }
    fun key(e: KeyEvent): Boolean {
        if (Overlay.activeKeyCapture!=null) return Overlay.handleKeyPressed(e)
        if (e.key()==InputConstants.KEY_ESCAPE) {
            when {
                Overlay.hasOpenDropdown -> Overlay.closeDropdown()
                settings.active -> settings.close()
                editor -> show(Page.MODULES)
                page==Page.MUSIC && music.back(offset) -> Unit
                bar.text.isNotEmpty() -> {bar.forceText("");bar.onChanged?.invoke("")}
                closeTime==0L -> closeTime=System.nanoTime()
            }
            return true
        }
        if(e.key()==InputConstants.KEY_F && e.hasControlDownWithQuirk()) {
            settings.close();show(Page.MODULES);Overlay.focusTextInput(bar,true);return true
        }
        if(e.key()==InputConstants.KEY_RETURN || e.key()==InputConstants.KEY_NUMPADENTER) {
            if(music.query.focused && page==Page.MUSIC) { music.search(offset,e.hasControlDownWithQuirk());return true }
            if(configs.edit.focused && page==Page.CONFIGS) { configs.save();offset.reset();return true }
        }
        if(bar.focused && bar.text.isNotBlank() && moduleList.isNotEmpty()) {
            when(e.key()) {
                InputConstants.KEY_DOWN,InputConstants.KEY_UP -> {
                    match=Math.floorMod(match+if(e.key()==InputConstants.KEY_DOWN) 1 else -1,moduleList.size)
                    offset.target=(match/3*49f-130f).coerceIn(0f,offset.maxY);return true
                }
                InputConstants.KEY_RETURN,InputConstants.KEY_NUMPADENTER -> {
                    moduleList.getOrNull(match)?.let { edit(it,493f,277f) };return true
                }
            }
        }
        if(Overlay.handleKeyPressed(e)) return true
        return false
    }
}
