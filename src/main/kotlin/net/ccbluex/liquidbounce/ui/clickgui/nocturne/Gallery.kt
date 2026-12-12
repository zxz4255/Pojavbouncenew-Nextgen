package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleClickGui
import net.ccbluex.liquidbounce.ui.common.UiDraw
import net.ccbluex.liquidbounce.utils.client.clientIdentifier
import net.minecraft.resources.Identifier
import kotlin.math.*

/** Cropped, manually masked silhouettes from the supplied clip, with vanilla generated
 * item depth. This is a client presentation layer, not a change to inventory or attributes. */
object Gallery {
    private val titles = listOf(
        "Green Soul Sword",
        "Lava Container Sword",
        "Mega Light Sword",
        "Red Gold Sword",
        "Royal Sword",
        "Simply Magic Sword",
        "Amethyst Sword",
        "Beast Sword",
        "Dark Sword",
        "Electric Sword",
        "Gold Sword",
        "Ice Sword",
        "Lava Sword Active",
        "Lava Sword",
        "Light Sword",
        "Plant Sword",
        "Princess Sword",
        "Shadow Sword",
        "Flamberg",
        "Gem Sword",
        "Geode Cleaver",
        "Silver Claymore",
        "Twisted Sword",
        "Underground Dwellers Sword",
        "Vampiric Blade",
        "Feder Sword",
        "Gladiator Axe"
    )
    private val models=Array(titles.size) { clientIdentifier("nocturne/a$it") }
    @JvmStatic fun selected(): Identifier? = models.getOrNull(ModuleClickGui.gallerySkin)

    internal fun render(ui: NocturneCanvas,scroll: Scroll,inset: Float) = with(ui) {
        val total=(titles.size+2)/3
        scroll.step(total*212f-586f,dt)
        clip(240f,37f,903f,605f) {
            for (j in titles.indices) {
                val y=57f+(j/3)*212f-scroll.y+inset
                if (y+193f<37f || y>642f) continue
                val x=245f+(j%3)*304.5f
                val selected=ModuleClickGui.gallerySkin==j
                val hover=anim("gallery$j",inside(x,y,285f,192f),19f)
                val phase=time*1.46f+j*1.7f
                val glow=mix(0xff94ddff.toInt(),0xffffe7aa.toInt(),.5f+.5f*sin(phase))
                rect(x,y,285f,192f,mix(WELL,0x34ffffff,hover),31f,if (selected) glow else 0,2.3f)
                val pose=ctx.pose(); pose.pushMatrix()
                pose.translate(x+142.5f,y+70f+sin(phase)*2f)
                pose.rotate(.093f*sin(phase))
                pose.scale(.966f+.036f*cos(phase)+hover*.05f,.99f+.05f*hover)
                UiDraw.drawRoundedTexture(ctx,art("a$j"),-128f,-60f,256f,120f,0f,pixelated=false)
                pose.popMatrix()
                val footer=55f*hover
                if (footer>.2f) clip(x,y+192f-footer,285f,footer) { rect(x,y+84f,285f,108f,WHITE,31f) }
                val col=mix(WHITE,INK,hover)
                if (selected && hover<.4f) icon("check",x+100f,y+164f,17f,glow)
                center(when { selected -> "Selected"; hover>.4f -> "Select"; else -> titles[j] },
                    x+142.5f+if(selected && hover<.4f) 10f else 0f,y+164f,17.5f,col,266f)
                hit(x,y,285f,192f) { b,_,_ ->
                    if (b==0 || b==1) ModuleClickGui.gallerySkin=if (b==1 || selected) -1 else j
                }
            }
        }
    }
}
