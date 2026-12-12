package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.config.OptionalInclusion
import net.ccbluex.liquidbounce.config.autoconfig.AutoConfig
import net.ccbluex.liquidbounce.config.autoconfig.IncludeConfiguration
import net.ccbluex.liquidbounce.features.marketplace.autoconfig.ConfigTracker
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.ui.common.UiTextEditState
import net.ccbluex.liquidbounce.ui.common.UiLocalization as L
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The same local .json format as CommandLocalConfig. A new name never overwrites an existing file. */
internal class Profiles {
    private val folder get()=ConfigSystem.userConfigsFolder
    private var files=emptyList<File>()
    private var age=0f
    private var message=""
    val edit=UiTextEditState(maxLength=48)
    private companion object {
        private var current=""
        private val formatter=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
    }
    fun scan() {
        files=folder.listFiles { f -> f.extension.equals("json",true) && Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        if(files.none { it.nameWithoutExtension==current }) current=""
    }
    private fun note(s: String) { message=s;age=3.8f }
    fun save() {
        val name=edit.text.trim()
        if(name.isEmpty() || name.startsWith('.') || name.endsWith('.') || name.any { it in "\\/:*?\"<>|" || it.isISOControl() }) {
            note(L.text("Enter a valid file name","请输入有效的配置名"));return
        }
        if (files.any { it.nameWithoutExtension.equals(name,true) }) {
            note(L.text("Name already exists","配置名已存在"));return
        }
        runCatching {
            folder.mkdirs()
            val pending=Files.createTempFile(folder.toPath(),"profile-",".tmp")
            try {
                Files.newBufferedWriter(pending).use {
                    AutoConfig.serializeAutoConfig(it,IncludeConfiguration(true,true,OptionalInclusion.entries.toSet()),
                        marketplaceItemId=ConfigTracker.trackedItemId)
                }
                Files.move(pending,folder.resolve("$name.json").toPath())
            } finally {
                AutoConfig.includeConfiguration=IncludeConfiguration.DEFAULT
                Files.deleteIfExists(pending)
            }
            current=name;edit.forceText("");scan()
            note(L.text("Saved $name","已保存 $name"))
        }.onFailure { note(it.message ?: "Cannot save") }
    }
    private fun load(file: File) {
        runCatching {
            require(Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))
            val parsed=file.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
            AutoConfig.withLoading { AutoConfig.loadAutoConfig(parsed) }
            current=file.nameWithoutExtension
            ConfigTracker.loadedLocal(current,parsed.get("marketplaceItemId")?.asInt,false)
            ConfigSystem.store(ModuleManager.modulesConfig)
            note(L.text("Applied $current","已应用 $current"))
        }.onFailure { note(it.message ?: "Cannot open") }
    }
    fun draw(ui: NocturneCanvas,scroll: Scroll,inset: Float)=with(ui) {
        age-=dt
        val header=73f+inset
        rect(245f,header,893f,104f,WELL,31f)
        label(L.text("Configs","配置"),267f,header+36f,22f)
        val role=current.ifBlank { "default" }
        label(if (age>0f) message else L.text("In use: $role  ·  ${files.size} saved","正在使用：$role  ·  已保存 ${files.size} 个"),
            267f,header+67f,16f,MID,486f)
        field(edit,777f,header+27f,276f,50f,19f,L.text("New config name","新配置名称"))
        dot(1104f,header+52f,26f,WELL);icon("plus",1104f,header+52f,20f,if(inside(1079f,header+27f,50f,50f)) WHITE else OFF)
        hit(1079f,header+27f,50f,50f) { b,_,_ -> if(b==0) { save();scroll.reset() } }
        val temp=if (current.isEmpty()) 1 else 0
        scroll.step((files.size+temp+2)/3 * 141f-420f,dt)
        clip(243f,191f,903f,435f) {
            for (i in 0 until files.size+temp) {
                val x=245f+(i%3)*304.5f;val y=204f+(i/3)*141f-scroll.y+inset
                if (y>626f || y+119f<191f) continue
                val file=files.getOrNull(i-temp)
                val name=file?.nameWithoutExtension ?: "default"
                val used=file==null || current==name
                val hover=anim("file$i",inside(x,y,285f,119f))
                rect(x,y,285f,119f,mix(WELL,0x58030508,hover),29f,opacity(0x29ffffff,hover))
                label(name,x+21f,y+32f,21f,WHITE,174f)
                if (used || hover>.25f) {
                    rect(x+202f,y+19f,61f,26f,WHITE,13f)
                    center(if (used) L.text("IN USE","使用中") else L.text("LOAD","载入"),x+232f,y+32f,13f,INK)
                }
                val date=if (file==null || System.currentTimeMillis()-file.lastModified()<60_000L)
                    L.text("Edited just now","刚刚编辑") else formatter.format(Instant.ofEpochMilli(file.lastModified()))
                label(date,x+21f,y+62f,16f,MID,252f)
                val count=ModuleManager.count { it.enabled }
                label(if(used) L.text("$count modules on","已开启 $count 个模块") else "${(file?.length() ?: 0)/1024} KB",x+21f,y+89f,16f,OFF)
                hit(x,y,285f,119f) { b,_,_ -> if (b==0 && file!=null) load(file) }
            }
        }
    }
}
