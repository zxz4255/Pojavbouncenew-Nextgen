package net.ccbluex.liquidbounce.ui.clickgui.nocturne

import com.mojang.blaze3d.Blaze3D
import net.ccbluex.liquidbounce.features.module.modules.misc.music.*
import net.ccbluex.liquidbounce.ui.clickgui.setting.SettingOverlayManager
import net.ccbluex.liquidbounce.ui.common.UiDraw
import net.ccbluex.liquidbounce.ui.common.UiLocalization as L
import net.ccbluex.liquidbounce.ui.common.UiTextEditState
import java.net.URI
import kotlin.math.min

/** Reuses the client's playback queue, cover cache and provider state. QQ Music is explicitly
 * a link to the official web player, never a disguised second NetEase or Kugou provider. */
internal class MusicPage {
    private enum class View { PICKS, SEARCH, RESULTS, RECORDS, MINE }
    private val player get()=MusicManager
    private var mode=View.PICKS
    private var previous=View.PICKS
    private var stageAge=0f
    private var qr=false
    private var drawer=false
    private var scrollTop=0f
    val query=UiTextEditState(maxLength=200)
    fun open() {
        if (player.home.isEmpty()) player.loadHome()
        if (player.profile==null) player.refreshProfile()
        mode=View.PICKS; stageAge=0f
    }
    fun close() {
        if(qr) player.cancelQrLogin()
        qr=false;drawer=false
    }
    fun back(scroll: Scroll): Boolean {
        when {
            qr || drawer -> close()
            mode==View.PICKS -> return false
            mode==View.RECORDS -> {mode=previous;scroll.target=scrollTop;scroll.y=scrollTop}
            else -> {mode=View.PICKS;scroll.reset()}
        }
        stageAge=0f;return true
    }
    fun search(scroll: Scroll,lists: Boolean=false) {
        val q=query.text.trim()
        if (q.isBlank()) { mode=View.PICKS;scroll.reset();return }
        val isList=lists && player.provider!=MusicProvider.BILIBILI
        player.search(q,if(isList) MusicManager.SearchKind.PLAYLIST else MusicManager.SearchKind.SONG)
        mode=if(isList) View.RESULTS else View.SEARCH
        stageAge=0f;scroll.reset()
        SettingOverlayManager.clearTextInputFocus(commit=false)
    }
    private fun stamp(ms: Long): String {
        val s=ms.coerceAtLeast(0L)/1000
        return "${s/60}:${(s%60).toString().padStart(2,'0')}"
    }
    private fun NocturneCanvas.cover(url: String,x: Float,y: Float,size: Float,r: Float) {
        val art=if (url.isNotEmpty()) CoverCache.get(url,0,if(size>=160f) 240 else 112) else null
        if (art!=null) UiDraw.drawRoundedTexture(ctx,art,x,y,size,size,r,argb=opacity(WHITE,alpha),pixelated=false)
        else { rect(x,y,size,size,WELL,r);icon("music",x+size*.5f,y+size*.5f,size*.32f,OFF) }
    }
    private fun NocturneCanvas.top(scroll: Scroll,y: Float) {
        rect(245f,y,893f,64f,WELL,31f)
        val cy=y+32f
        val service=player.provider
        val alt=service==MusicProvider.BILIBILI
        val tabs=listOf("NetEase",if(alt) "Bilibili" else "QQ Music","Kugou")
        for (i in 0..2) {
            val x=261f+i*90.5f
            val state=when(i){0->service==MusicProvider.NETEASE;2->service==MusicProvider.KUGOU;else->alt}
            val t=anim("music-service$i",state,21f,true)
            rect(x,cy-18f,88f,36f,opacity(WHITE,t),18f)
            center(tabs[i],x+44f,cy,16f,mix(if(inside(x,cy-18f,88f,36f)) WHITE else OFF,INK,t))
            hit(x,cy-19f,88f,38f) { b,_,_ ->
                if(i==1 && !alt && b==0) drawer=true
                else {
                    val next=when(i) {0 -> MusicProvider.NETEASE; 1 -> MusicProvider.BILIBILI; else -> MusicProvider.KUGOU}
                    if(service!=next) player.setProvider(next) else if(player.home.isEmpty()) player.loadHome()
                    mode=View.PICKS;query.forceText("");stageAge=0f;scroll.reset()
                }
            }
        }
        field(query,545f,cy-21f,469f,42f,16f,L.text("Search songs and playlists","搜索歌曲和歌单"),true)
        hit(547f,cy-21f,40f,42f) { b,_,_ -> search(scroll,b==1) }
        rect(1028f,cy-21f,97f,42f,WELL,21f)
        icon("login",1050f,cy,18f,OFF)
        label(player.profile?.nickname ?: L.text("Login","登录"),1068f,cy,16f,WHITE,54f)
        hit(1028f,cy-21f,97f,42f) { _,_,_ ->
            if(player.profile!=null) {player.loadMyPlaylists();mode=View.MINE;scroll.reset()}
            else if (service!=MusicProvider.BILIBILI) {qr=true;player.startQrLogin(false)}
            else drawer=true
        }
    }
    private fun NocturneCanvas.transport(y: Float) {
        val song=player.current
        rect(245f,y,893f,94f,0x49040509,29f)
        cover(song?.cover(112).orEmpty(),261f,y+14f,66f,15f)
        val msg=player.playbackError() ?: if (player.isLoadingTrack()) L.text("Loading...","加载中…") else ""
        val shift=if(msg.isNotBlank()) -9f else 1f
        label(song?.name ?: L.text("Nothing playing","暂无播放"),341f,y+32f+shift,18f,WHITE,210f)
        label(song?.artist ?: L.text("Pick a song","选择歌曲"),341f,y+55f+shift,14f,MID,213f)
        if(msg.isNotBlank()) label(msg,341f,y+66f,14f,OFF,208f)
        val cy=y+31f
        val names=arrayOf("shuffle","prev",if (player.isPlaying()) "pause" else "play","next","repeat")
        val xs=floatArrayOf(646f,693f,747f,800f,848f)
        for (i in xs.indices) {
            val x=xs[i]
            val hot=inside(x-21f,cy-21f,42f,42f)
            if(i==2) dot(x,cy,23.5f,WHITE) else if(hot) dot(x,cy,21f,0x20ffffff)
            val on=(i==0 && player.shuffle()) || (i==4 && player.repeat()!=MusicManager.Repeat.OFF)
            icon(names[i],x,cy,if(i==2) 22f else 20f,when { i==2->INK;hot || on->WHITE;else->OFF })
            if(i==4 && player.repeat()==MusicManager.Repeat.ONE) center("1",x,cy,10f)
            hit(x-21f,cy-21f,42f,42f) { b,_,_ -> if(b==0) when(i) {
                0 -> player.toggleShuffle();1 -> player.previous();2 -> player.togglePlay();3 -> player.next();4 -> player.cycleRepeat()
            } }
        }
        val duration=player.durationMs().coerceAtLeast(0);val elapsed=player.positionMs().coerceAtLeast(0)
        label(stamp(elapsed),600f,y+74f,14.5f,MID,56f,align=1f)
        slider(618f,y+74f,258f,elapsed.toFloat()/duration.coerceAtLeast(1)) { p -> if(duration>0) player.seek((duration*p).toLong()) }
        label(stamp(duration),893f,y+74f,14.5f,MID,51f)
        icon("sound",958f,y+47f,18f,OFF)
        slider(984f,y+47f,126f,player.volume()) { p->player.setVolume(p) }
    }
    private fun NocturneCanvas.catalog(scroll: Scroll,y: Float) {
        val lists=when(mode) {View.RESULTS -> player.playlistSearchResults; View.MINE -> player.myPlaylists;else -> player.home}
        val tracks=if(mode==View.SEARCH) player.searchResults else player.playlistTracks
        val listing=mode==View.PICKS || mode==View.RESULTS || mode==View.MINE
        val heading=when(mode) {
            View.PICKS -> L.text("Recommended","推荐歌单")
            View.SEARCH,View.RESULTS -> player.searchQuery
            View.RECORDS -> player.playlistTitle
            View.MINE -> L.text("My playlists","我的歌单")
        }
        if(mode!=View.PICKS) {
            dot(264f,y,19f,0x24000000);icon("back",264f,y,19f)
            hit(245f,y-21f,42f,42f) { _,_,_ -> back(scroll) }
        }
        label(heading,if(mode==View.PICKS) 254f else 301f,y,21.5f,WHITE,727f)
        if(mode==View.SEARCH || mode==View.RESULTS) {
            label(if(listing) L.text("Songs","歌曲") else L.text("Playlists","歌单"),1115f,y,16f,MID,align=1f)
            hit(1000f,y-20f,136f,40f) { _,_,_ -> search(scroll,!listing) }
        }
        val busy=when(mode) {View.SEARCH,View.RESULTS -> player.searching(); View.RECORDS -> player.playlistLoading();View.MINE -> player.myPlaylistsLoading();else -> player.homeLoading()}
        val count=if(listing) lists.size else tracks.size
        if(count==0) {
            val feedback=when {
                busy -> L.text("Loading...","加载中…")
                mode==View.RECORDS -> player.playlistError()
                mode==View.SEARCH || mode==View.RESULTS -> player.searchError()
                player.provider==MusicProvider.BILIBILI -> L.text("Search for a title above","请在上方输入关键词")
                else -> L.text("No recommendations · Click to reload","暂无推荐 · 点击重试")
            }
            center(feedback ?: L.text("No tracks","没有歌曲"),692f,328f,18f,MID,815f)
            hit(443f,301f,500f,52f) { _,_,_ -> if(!busy && mode==View.PICKS) player.loadHome() }
        }
        scroll.step(if(listing) (count+3)/4*261f-339f else count*75f-322f,dt)
        clip(244f,181f,896f,340f) {
            if (listing) {
                for ((i,item) in lists.withIndex()) {
                    val x=245f+(i%4)*228.2f;val t=y+24f+(i/4)*261f-scroll.y
                    if(t>521f || t+239f<181f) continue
                    val lift=anim("cover$i",inside(x,t,209f,232f))*4f
                    cover(item.cover(240),x,t-lift,209f,29f)
                    label(item.name,x+3f,t+224f-lift,17.5f,MID,204f)
                    hit(x,t,209f,236f) { b,_,_ -> if (b==0) {
                        previous=mode;mode=View.RECORDS;scrollTop=scroll.y;scroll.reset();player.openPlaylist(item);stageAge=0f
                    } }
                }
            } else {
                for ((i,song) in tracks.withIndex()) {
                    val t=y+41f+75f*i-scroll.y
                    if(t>521f || t+64f<181f) continue
                    val active=player.current?.sameTrack(song)==true
                    val f=anim("track$i",inside(245f,t,893f,64f))
                    rect(245f,t,893f,64f,mix(WELL,0x54000811,f),22f,if(active) 0x84ffffff.toInt() else 0)
                    cover(song.cover(112),258f,t+9f,46f,12f)
                    if (f>.35f || active) {
                        rect(258f,t+9f,46f,46f,0x6b000000,12f)
                        icon(if(active && (player.isPlaying() || player.isLoadingTrack())) "pause" else "play",281f,t+32f,18f)
                    }
                    label(song.name,323f,t+22f,17.5f,if (active) 0xffa9e8f2.toInt() else WHITE,711f)
                    label(song.artist,323f,t+44f,14.2f,MID,717f)
                    label(stamp(song.durationMs),1116f,t+32f,14.2f,MID,align=1f)
                    hit(245f,t,893f,64f) { b,_,_ -> if (b==0) {
                        if (active) player.togglePlay() else player.play(song,tracks)
                    } else if (b==1) player.toggleFavorite(song) }
                }
            }
        }
    }
    private fun NocturneCanvas.dialog(scroll: Scroll) {
        hit(0f,0f,1210f,678f) { _,_,_ -> close() }
        if (drawer) {
            glass(496f,205f,398f,202f,30f,true)
            center("QQ Music",695f,244f,22f)
            center(L.text("QQ Music opens the official web player.","QQ 音乐将打开官方网页版。"),695f,285f,16f,MID)
            for(i in 0..1) {
                val x=522f+i*182f
                rect(x,326f,165f,45f,if(i==0) WHITE else WELL,23f)
                center(if(i==0) "QQ Music ↗" else "Bilibili",x+82.5f,348f,17f,if(i==0) INK else WHITE)
                hit(x,326f,165f,45f) { _,_,_ ->
                    if(i==0) Blaze3D.openUri(URI("https://y.qq.com/"))
                    else {player.setProvider(MusicProvider.BILIBILI);scroll.reset();mode=View.PICKS}
                    close()
                }
            }
        } else if (qr) {
            glass(525f,143f,328f,373f,31f,true)
            center("${player.provider.label} · ${L.text("Login","登录")}",689f,181f,19f)
            val matrix=player.qrMatrix
            if (matrix!=null && matrix.isNotEmpty()) {
                val cell=219f/matrix.size
                rect(568f,200f,242f,242f,WHITE,7f)
                for (j in matrix.indices) {
                    var i=0
                    while(i<matrix[j].size) {
                        if(!matrix[j][i]) {i++;continue}
                        val start=i
                        while(i<matrix[j].size && matrix[j][i]) i++
                        rect(579.5f+cell*start,211.5f+cell*j,(i-start)*cell+.15f,cell+.15f,0xff000000.toInt())
                    }
                }
            }
            val state=player.qrState
            val retry=state==MusicManager.QrState.EXPIRED || state==MusicManager.QrState.ERROR
            center(if (retry) L.text("Retry","重试") else state.name,689f,472f,17f,MID)
            if(retry) hit(601f,450f,176f,43f) { _,_,_ -> player.startQrLogin(false) }
            if(state==MusicManager.QrState.SUCCESS) close()
        }
    }
    fun draw(ui: NocturneCanvas,scroll: Scroll,inset: Float) = with(ui) {
        CoverCache.tick();stageAge+=dt
        top(scroll,58f+inset)
        val fade=ease(stageAge/.31f);val old=alpha;alpha*=fade
        catalog(scroll,158f+inset+29f*(1f-fade));alpha=old
        transport(534f+inset*.35f)
        if(qr || drawer) dialog(scroll)
    }
}
