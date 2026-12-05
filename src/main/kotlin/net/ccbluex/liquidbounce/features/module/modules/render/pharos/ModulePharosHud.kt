/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
@file:Suppress(
    "MagicNumber",
    "LongMethod",
    "LongParameterList",
    "TooManyFunctions",
    "CognitiveComplexMethod",
    "ComplexCondition",
)

package net.ccbluex.liquidbounce.features.module.modules.render.pharos

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.BlockCountChangeEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.misc.SelfDestruct.isDestructed
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.features.module.modules.misc.music.CoverCache
import net.ccbluex.liquidbounce.features.module.modules.misc.music.MusicIsland
import net.ccbluex.liquidbounce.features.module.modules.misc.music.MusicManager
import net.ccbluex.liquidbounce.features.module.modules.world.scaffold.ModuleScaffold
import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinHudAccessor
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.utils.DistanceFadeUniformValueGroup
import net.ccbluex.liquidbounce.ui.common.UiAnimation
import net.ccbluex.liquidbounce.ui.common.UiDraw
import net.ccbluex.liquidbounce.ui.common.UiFontWeight
import net.ccbluex.liquidbounce.ui.common.UiLocalization
import net.ccbluex.liquidbounce.ui.common.UiPalette
import net.ccbluex.liquidbounce.ui.hud.HudComponentManager
import net.ccbluex.liquidbounce.ui.hud.HudComponentTweak
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.combat.EntityTaggingManager
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.combat.shouldBeShown
import net.ccbluex.liquidbounce.utils.entity.cameraDistanceSq
import net.ccbluex.liquidbounce.utils.math.sq
import net.ccbluex.liquidbounce.utils.render.WorldToScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.resources.DefaultPlayerSkin
import net.minecraft.network.chat.numbers.NumberFormat
import net.minecraft.network.chat.numbers.StyledFormat
import net.minecraft.util.ARGB
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.PlayerScoreEntry
import net.minecraft.world.scores.PlayerTeam
import java.awt.Color
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pharos HUD Suite (100% faithful replication of `video2.mp4`)
 *
 * Replicates all 9 dynamic HUD components across all 3 visual presets shown in `video2.mp4`:
 * - **LiquidGlass** (`111`): Frosted refracting liquid-glass pills with animated vertical glowing
 *   liquid-wave meniscus fills (TargetHUD, Blocks Counter, Potions, Watermark, ArrayList, Music, Armor, Scoreboard, Notifications).
 * - **DarkGlass** (`Black`): Deep obsidian frosted cards with glowing colored circular potion countdown rings,
 *   animated flowing sine-wave Scaffold progress curve + traveling white corner highlight arc, bold white+gray
 *   ArrayList with continuous right accent bar, and animated circular Enabled/Disabled notifications.
 * - **Classic** (`Normal`): Crisp dark translucent TargetHUD with vivid green HP bar & target armor row,
 *   runner-badge Blocks Counter with emerald corner arc, and neon-accented ArrayList.
 */
object ModulePharosHud : ClientModule("PharosHUD", ModuleCategories.RENDER) {

    enum class Preset(override val tag: String) : Tagged {
        LIQUID_GLASS("LiquidGlass"),
        DARK_GLASS("DarkGlass"),
        CLASSIC("Classic"),
    }

    val preset by enumChoice("Preset", Preset.LIQUID_GLASS)
    val replaceDefaultHud by boolean("ReplaceDefaultHud", true)
    private val glassBlur by float("GlassBlur", 1.25f, 0.35f..2.6f)
    private val accentColor by color("AccentColor", Color4b(72, 232, 134, 255))

    // =========================================================================
    // 1. Watermark
    // =========================================================================
    private object WatermarkGroup : ToggleableValueGroup(ModulePharosHud, "Watermark", enabled = true) {
        val brand by text("Brand", "Pharos")
        val showFps by boolean("ShowFPS", true)
        val showPing by boolean("ShowPing", true)
        val offsetX by float("OffsetX", 18f, 0f..400f)
        val offsetY by float("OffsetY", 16f, 0f..300f)
    }

    // =========================================================================
    // 2. ArrayList
    // =========================================================================
    private object ArrayListGroup : ToggleableValueGroup(ModulePharosHud, "ArrayList", enabled = true) {
        val showTags by boolean("ShowTags", true)
        val hideRender by boolean("HideRender", false)
        val offsetX by float("OffsetX", 16f, 0f..300f)
        val offsetY by float("OffsetY", 16f, 0f..300f)
    }

    // =========================================================================
    // 3. TargetHUD
    // =========================================================================
    private object TargetHudGroup : ToggleableValueGroup(ModulePharosHud, "TargetHUD", enabled = true) {
        val followTarget by boolean("FollowTarget", true)
        val offsetX by float("OffsetX", 34f, -400f..400f)
        val offsetY by float("OffsetY", 10f, -300f..300f)
        val previewWhenIdle by boolean("PreviewWhenIdle", false)
    }

    // =========================================================================
    // 4. Scaffold / Blocks Counter
    // =========================================================================
    private object BlocksGroup : ToggleableValueGroup(ModulePharosHud, "BlocksCounter", enabled = true) {
        val alwaysShow by boolean("AlwaysShow", false)
        val showWhenHoldingBlock by boolean("ShowWhenHoldingBlock", true)
        val maxStackRef by int("ReferenceMaxBlocks", 64, 16..256)
        val offsetY by float("OffsetY", 132f, 40f..400f)
    }

    // =========================================================================
    // 5. Potion Effects
    // =========================================================================
    private object PotionsGroup : ToggleableValueGroup(ModulePharosHud, "Potions", enabled = true) {
        val offsetX by float("OffsetX", 18f, 0f..400f)
        val offsetY by float("OffsetY", 136f, 40f..600f)
    }

    // =========================================================================
    // 6. Notifications
    // =========================================================================
    private object NotificationsGroup : ToggleableValueGroup(ModulePharosHud, "Notifications", enabled = true) {
        val durationSec by float("Duration", 3.0f, 1.2f..6.0f, "s")
        val offsetX by float("OffsetX", 20f, 0f..300f)
        val offsetY by float("OffsetY", 22f, 0f..300f)
    }

    // =========================================================================
    // 7. Armor & Held Item Dock
    // =========================================================================
    private object ArmorDockGroup : ToggleableValueGroup(ModulePharosHud, "ArmorDock", enabled = true) {
        val includeHeldItem by boolean("IncludeHeldItem", true)
        val offsetY by float("OffsetY", 104f, 40f..300f)
    }

    // =========================================================================
    // 8. Music & Lyrics Card
    // =========================================================================
    private object MusicCardGroup : ToggleableValueGroup(ModulePharosHud, "MusicCard", enabled = true) {
        val showLyrics by boolean("ShowLyrics", true)
        val showIdlePreview by boolean("ShowIdlePreview", false)
        val offsetY by float("OffsetY", 16f, 0f..300f)
    }

    // =========================================================================
    // 9. Scoreboard
    // =========================================================================
    private object ScoreboardGroup : ToggleableValueGroup(ModulePharosHud, "Scoreboard", enabled = true) {
        val hideRedScores by boolean("HideRedScores", true)
        val offsetX by float("OffsetX", 16f, 0f..300f)
        val offsetY by float("OffsetY", 24f, -200f..300f)
    }

    // =========================================================================
    // 10. Pharos Player ESP (video2.mp4 lavender-white silhouette + white contour + bloom)
    // =========================================================================
    private object PlayerEspGroup : ToggleableValueGroup(ModulePharosHud, "PlayerESP", enabled = true) {
        val onlyPlayers by boolean("OnlyPlayers", true)
        val color by color("Color", Color4b(186, 196, 255, 255))
        val rimColor by color("RimColor", Color4b(255, 255, 255, 255))
        val friendColor by color("Friends", Color4b.GREEN)
        val invisibleColor by color("Invisible", Color4b.ORANGE)
        val fillAlpha by float("FillAlpha", 0.42f, 0.0f..0.90f)
        val outlineWidth by float("OutlineWidth", 1.8f, 0.8f..4.0f, "px")
        val bloomRadius by float("BloomRadius", 10.5f, 2.0f..18.0f, "px")
        val bloomStrength by float("BloomStrength", 0.85f, 0.0f..1.50f)
        val maxDistance by float("MaximumDistance", 128f, 8f..256f)
    }

    // =========================================================================
    // 11. Pharos Chest ESP (video2.mp4 kf_080/088 mint-aqua crystal box ESP)
    // =========================================================================
    private object ChestEspGroup : ToggleableValueGroup(ModulePharosHud, "ChestESP", enabled = true) {
        val chestColor by color("Chest", Color4b(88, 232, 202, 255)).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val barrelColor by color("Barrel", Color4b(92, 224, 212, 255)).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val enderChestColor by color("EnderChest", Color4b(180, 134, 255, 255)).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val shulkerColor by color("ShulkerBox", Color4b(190, 140, 220, 255)).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val outline by boolean("Outline", true).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val fillAlpha by int("FillAlpha", 118, 20..220).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val outlineAlpha by int("OutlineAlpha", 235, 40..255).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val hideOpened by boolean("HideOpened", false).onChanged {
            PharosChestEspRenderer.markDirty()
        }
        val maxDistance by float("MaximumDistance", 96f, 8f..256f)
        val distanceFade = tree(DistanceFadeUniformValueGroup())

        override fun onEnabled() {
            PharosChestEspRenderer.syncSubscription()
        }

        override fun onDisabled() {
            PharosChestEspRenderer.syncSubscription()
        }
    }

    init {
        tree(WatermarkGroup)
        tree(ArrayListGroup)
        tree(TargetHudGroup)
        tree(BlocksGroup)
        tree(PotionsGroup)
        tree(NotificationsGroup)
        tree(ArmorDockGroup)
        tree(MusicCardGroup)
        tree(ScoreboardGroup)
        tree(PlayerEspGroup)
        tree(ChestEspGroup)
        PharosChestEspRenderer
    }

    override val running: Boolean
        get() = super.running && inGame && !isDestructed

    @JvmStatic
    fun isPlayerEspActive(): Boolean = running && PlayerEspGroup.enabled

    @JvmStatic
    fun shouldRenderPlayerEsp(entity: Entity): Boolean {
        if (!isPlayerEspActive()) return false
        if (entity !is LivingEntity || entity === mc.player) return false
        if (PlayerEspGroup.onlyPlayers) {
            if (entity !is Player) return false
        } else if (!entity.shouldBeShown()) {
            return false
        }
        return entity.position().cameraDistanceSq() <= PlayerEspGroup.maxDistance.sq()
    }

    @JvmStatic
    fun getPlayerEspColor(entity: LivingEntity): Int {
        if (entity.hurtTime > 0) return Color4b.RED.argb
        if (entity.isInvisible) return PlayerEspGroup.invisibleColor.argb
        if (entity is Player) {
            if (FriendManager.isFriend(entity) && PlayerEspGroup.friendColor.a > 0) {
                return PlayerEspGroup.friendColor.argb
            }
            EntityTaggingManager.getTag(entity).color?.let { return it.argb }
        }
        return PlayerEspGroup.color.argb
    }

    fun playerEspFillAlpha(): Float = PlayerEspGroup.fillAlpha
    fun playerEspOutlineWidth(): Float = PlayerEspGroup.outlineWidth
    fun playerEspBloomRadius(): Float = PlayerEspGroup.bloomRadius
    fun playerEspBloomStrength(): Float = PlayerEspGroup.bloomStrength
    fun playerEspRimColor(): Color4b = PlayerEspGroup.rimColor

    internal fun isChestEspEnabled(): Boolean = enabled && ChestEspGroup.enabled
    internal fun isChestEspActive(): Boolean = running && ChestEspGroup.enabled
    internal fun chestEspColor(kind: PharosChestEspRenderer.Kind): Color4b = when (kind) {
        PharosChestEspRenderer.Kind.CHEST -> ChestEspGroup.chestColor
        PharosChestEspRenderer.Kind.BARREL -> ChestEspGroup.barrelColor
        PharosChestEspRenderer.Kind.ENDER_CHEST -> ChestEspGroup.enderChestColor
        PharosChestEspRenderer.Kind.SHULKER -> ChestEspGroup.shulkerColor
    }
    internal fun chestEspOutline(): Boolean = ChestEspGroup.outline
    internal fun chestEspFillAlpha(): Int = ChestEspGroup.fillAlpha
    internal fun chestEspOutlineAlpha(): Int = ChestEspGroup.outlineAlpha
    internal fun chestEspHideOpened(): Boolean = ChestEspGroup.hideOpened
    internal fun chestEspMaxDistance(): Float = ChestEspGroup.maxDistance
    internal fun chestEspDistanceFade(): DistanceFadeUniformValueGroup = ChestEspGroup.distanceFade

    fun suppressesVanillaTweak(tweak: HudComponentTweak): Boolean {
        if (!running) return false
        return when (tweak) {
            HudComponentTweak.DISABLE_SCOREBOARD -> ScoreboardGroup.enabled
            HudComponentTweak.DISABLE_STATUS_EFFECT_OVERLAY -> PotionsGroup.enabled
            else -> false
        }
    }

    // =========================================================================
    // Animation & Live State
    // =========================================================================
    private val dtTracker = UiAnimation.DeltaTracker()
    private var timeSec = 0f

    // ArrayList per-module animation entries (keeps exiting modules smoothly gliding out!)
    private class ArrayListEntry(
        val module: ClientModule,
        var nameStr: String = "",
        var tagStr: String = "",
        var nameW: Float = 0f,
        var tagW: Float = 0f,
        var totalW: Float = 0f,
        var slide: Float = 0f,
        var animY: Float = Float.NaN,
        var active: Boolean = false,
    )

    private val arrayEntries = LinkedHashMap<ClientModule, ArrayListEntry>(64)
    private val activeArrayRows = ArrayList<ArrayListEntry>(64)
    private val visibleArrayRows = ArrayList<ArrayListEntry>(64)
    private var lastArrayListBottomY = 0f

    // TargetHUD state
    private var currentTarget: LivingEntity? = null
    private var lastTargetMs = 0L
    private var targetPopAnim = 0f
    private var targetHpAnim = 1f
    private var targetPrevHp = -1f
    private var targetSloshEnergy = 0f
    private var targetHurtShake = 0f
    private var targetScreenX = Float.NaN
    private var targetScreenY = Float.NaN

    // Scaffold / Blocks state
    private var scaffoldBlock: Block? = null
    private var scaffoldEventCount: Int? = null
    private var blocksPopAnim = 0f
    private var blocksFillAnim = 1f
    private var blocksSloshEnergy = 0f
    private var prevBlockCount = -1
    private var smoothedBps = 0f
    private var lastPlayerX = Double.NaN
    private var lastPlayerZ = Double.NaN

    // Potion animation & max-duration state
    private class PotionAnim(
        var slide: Float = 0f,
        var animY: Float = Float.NaN,
        var maxDurationTicks: Int = 1,
        var lastSeenFrame: Long = 0L,
    )

    private val potionAnims = HashMap<String, PotionAnim>(16)
    private var frameCounter = 0L

    // Notification state
    private class PharosNotification(
        var title: String,
        var subtitle: String,
        var severity: NotificationEvent.Severity,
        var createdMs: Long,
        var slideX: Float = 1f,
        var animY: Float = Float.NaN,
        var alpha: Float = 0f,
    )

    private val notifications = CopyOnWriteArrayList<PharosNotification>()

    // Music animation state
    private var musicProgressAnim = 0f
    private var musicAlphaAnim = 0f
    private var lastLyricStr = ""
    private var lyricFadeAnim = 1f

    // Scoreboard smooth size state
    private var sbAnimW = 0f
    private var sbAnimH = 0f

    override fun onEnabled() {
        PharosChestEspRenderer.syncSubscription()
    }

    override fun onDisabled() {
        PharosChestEspRenderer.syncSubscription()
        arrayEntries.clear()
        potionAnims.clear()
        notifications.clear()
        currentTarget = null
        targetPopAnim = 0f
        blocksPopAnim = 0f
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        currentTarget = null
        targetScreenX = Float.NaN
        targetScreenY = Float.NaN
        lastPlayerX = Double.NaN
        lastPlayerZ = Double.NaN
        potionAnims.clear()
        PharosChestEspRenderer.syncSubscription()
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        val ent = event.entity
        if (ent is LivingEntity && ent != mc.player && ent.shouldBeAttacked()) {
            if (currentTarget !== ent) {
                targetPrevHp = ent.health + ent.absorptionAmount
            }
            currentTarget = ent
            lastTargetMs = System.currentTimeMillis()
            targetSloshEnergy = min(1.0f, targetSloshEnergy + 0.65f)
            targetHurtShake = 1.0f
        }
    }

    @Suppress("unused")
    private val blockCountHandler = handler<BlockCountChangeEvent> { event ->
        scaffoldBlock = event.nextBlock
        scaffoldEventCount = event.count
    }

    @Suppress("unused")
    private val notificationHandler = handler<NotificationEvent> { event ->
        if (!running || !NotificationsGroup.enabled) return@handler
        val now = System.currentTimeMillis()
        val isToggle = event.severity == NotificationEvent.Severity.ENABLED ||
            event.severity == NotificationEvent.Severity.DISABLED
        val cleanTitle = if (isToggle && event.message.isNotBlank()) event.message else event.title
        val cleanSubtitle = when (event.severity) {
            NotificationEvent.Severity.ENABLED -> UiLocalization.text("Enabled", "已开启")
            NotificationEvent.Severity.DISABLED -> UiLocalization.text("Disabled", "已关闭")
            else -> event.message
        }

        if (isToggle) {
            val existing = notifications.find {
                (it.severity == NotificationEvent.Severity.ENABLED || it.severity == NotificationEvent.Severity.DISABLED) &&
                    it.title.equals(cleanTitle, ignoreCase = true)
            }
            if (existing != null) {
                existing.subtitle = cleanSubtitle
                existing.severity = event.severity
                existing.createdMs = now
                notifications.remove(existing)
                notifications.add(0, existing)
                return@handler
            }
        }

        notifications.add(
            0,
            PharosNotification(
                title = cleanTitle,
                subtitle = cleanSubtitle,
                severity = event.severity,
                createdMs = now,
            )
        )
        while (notifications.size > 7) {
            notifications.removeAt(notifications.lastIndex)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        if (!lastPlayerX.isNaN() && !lastPlayerZ.isNaN()) {
            val dist = hypot(player.x - lastPlayerX, player.z - lastPlayerZ).toFloat()
            val instantBps = (dist * 20f).coerceIn(0f, 30f)
            smoothedBps += (instantBps - smoothedBps) * 0.25f
        }
        lastPlayerX = player.x
        lastPlayerZ = player.z
    }

    @Suppress("unused")
    private val overlayRenderHandler = handler<OverlayRenderEvent> { event ->
        if (!running) return@handler
        if (mc.gui.overlay() != null || mc.gui.hud.isHidden) return@handler
        val screen = mc.gui.screen()
        if (screen is DisconnectedScreen || screen is LevelLoadingScreen) return@handler

        renderAll(event.context, event.tickDelta)
    }

    private fun renderAll(ctx: GuiGraphicsExtractor, tickDelta: Float) {
        val dt = dtTracker.nextDeltaSeconds()
        timeSec += dt
        frameCounter++

        val guiW = mc.window.guiScaledWidth.toFloat()
        val guiH = mc.window.guiScaledHeight.toFloat()
        val hudW = guiW * HudComponentManager.WEB_HUD_BASE_SCALE
        val hudH = guiH * HudComponentManager.WEB_HUD_BASE_SCALE
        val cssToGui = 1f / HudComponentManager.WEB_HUD_BASE_SCALE // 0.5f

        val activePreset = preset
        PharosHudSurface.beginFrame(glassBlur)

        val prevScale = UiDraw.currentCanvasScale
        UiDraw.currentCanvasScale = prevScale * cssToGui
        ctx.pose().pushMatrix()
        ctx.pose().scale(cssToGui, cssToGui)

        try {
            if (WatermarkGroup.enabled) {
                renderWatermark(ctx, activePreset)
            }
            if (ArrayListGroup.enabled) {
                renderArrayList(ctx, activePreset, hudW, dt)
            } else {
                lastArrayListBottomY = 24f
            }
            if (ScoreboardGroup.enabled) {
                renderScoreboard(ctx, activePreset, hudW, hudH, dt)
            }
            if (PotionsGroup.enabled) {
                renderPotions(ctx, activePreset, dt)
            }
            if (MusicCardGroup.enabled) {
                renderMusicCard(ctx, activePreset, hudW, dt)
            }
            if (ArmorDockGroup.enabled) {
                renderArmorDock(ctx, activePreset, hudW, hudH)
            }
            if (BlocksGroup.enabled) {
                renderBlocksCounter(ctx, activePreset, hudW, hudH, dt)
            }
            if (TargetHudGroup.enabled) {
                renderTargetHud(ctx, activePreset, hudW, hudH, tickDelta, dt)
            }
            if (NotificationsGroup.enabled) {
                renderNotifications(ctx, activePreset, hudW, hudH, dt)
            }
        } finally {
            ctx.pose().popMatrix()
            UiDraw.currentCanvasScale = prevScale
            PharosHudSurface.endFrame()
        }
    }

    // =========================================================================
    // 1. WATERMARK (`Pharos | 169 fps | 37 ms`)
    // =========================================================================
    private fun renderWatermark(ctx: GuiGraphicsExtractor, style: Preset) {
        val brandStr = WatermarkGroup.brand.ifBlank { "Pharos" }
        val fpsText = if (WatermarkGroup.showFps) "${mc.fps} fps" else null
        val pingMs = mc.player?.let { p -> mc.connection?.getPlayerInfo(p.uuid)?.latency ?: 0 } ?: 0
        val pingText = if (WatermarkGroup.showPing) "$pingMs ms" else null

        val fontSize = 20f
        val statSize = 17.5f
        val padX = 16f
        val iconSize = 22f
        val gap = 10f
        val sepW = UiDraw.measureText("  |  ", statSize, UiFontWeight.REGULAR)

        val brandW = UiDraw.measureText(brandStr, fontSize, UiFontWeight.SEMIBOLD)
        var contentW = iconSize + gap + brandW
        if (fpsText != null) contentW += sepW + UiDraw.measureText(fpsText, statSize, UiFontWeight.MEDIUM)
        if (pingText != null) contentW += sepW + UiDraw.measureText(pingText, statSize, UiFontWeight.MEDIUM)

        val pillW = padX * 2f + contentW
        val pillH = 44f
        val x = WatermarkGroup.offsetX
        val y = WatermarkGroup.offsetY
        val radius = 15f

        when (style) {
            Preset.LIQUID_GLASS -> {
                PharosHudSurface.drawLiquidGlassWaveCard(
                    ctx, x, y, pillW, pillH, radius,
                    fillRatio = 1.0f,
                    sloshAmp = 0.22f,
                    wavePhase01 = (timeSec * 0.35f) % 1f,
                    tintRgb = 0x1A2638,
                    opacity = 0.94f,
                    shadowSpread = 8f,
                )
            }
            Preset.DARK_GLASS -> {
                PharosHudSurface.drawDarkFrostedCard(
                    ctx, x, y, pillW, pillH, radius,
                    opacity = 0.90f,
                    frostStrength = 0.72f,
                    rimStrength = 0.65f,
                    shadowSpread = 9f,
                )
            }
            Preset.CLASSIC -> {
                PharosHudSurface.drawClassicCard(ctx, x, y, pillW, pillH, radius = 8f, opacity = 0.90f)
                // Crisp emerald top accent line
                UiDraw.fillBox(ctx, x + 6f, y, pillW - 12f, 2.5f, accentColor.argb, radius = 1.2f)
            }
        }

        val emblemCol = if (style == Preset.CLASSIC) accentColor.argb else 0xFFFFFFFF.toInt()
        PharosHudSurface.drawPharosEmblem(ctx, x + padX, y + (pillH - iconSize) * 0.5f, iconSize, emblemCol)

        var curX = x + padX + iconSize + gap
        val brandLh = UiDraw.lineHeight(fontSize, UiFontWeight.SEMIBOLD)
        val statLh = UiDraw.lineHeight(statSize, UiFontWeight.MEDIUM)

        UiDraw.drawText(
            ctx, brandStr, curX, y + (pillH - brandLh) * 0.5f - 0.5f,
            fontSize, 0xFFFFFFFF.toInt(), UiFontWeight.SEMIBOLD, shadow = style == Preset.LIQUID_GLASS,
        )
        curX += brandW

        val sepCol = if (style == Preset.LIQUID_GLASS) 0x88FFFFFF.toInt() else 0x66B8C2D4
        val statCol = if (style == Preset.LIQUID_GLASS) 0xE8F4FAFF.toInt() else 0xD8C6CEDD.toInt()

        if (fpsText != null) {
            curX += UiDraw.drawText(ctx, "  |  ", curX, y + (pillH - statLh) * 0.5f, statSize, sepCol, UiFontWeight.REGULAR)
            curX += UiDraw.drawText(ctx, fpsText, curX, y + (pillH - statLh) * 0.5f, statSize, statCol, UiFontWeight.MEDIUM)
        }
        if (pingText != null) {
            curX += UiDraw.drawText(ctx, "  |  ", curX, y + (pillH - statLh) * 0.5f, statSize, sepCol, UiFontWeight.REGULAR)
            UiDraw.drawText(ctx, pingText, curX, y + (pillH - statLh) * 0.5f, statSize, statCol, UiFontWeight.MEDIUM)
        }
    }

    // =========================================================================
    // 2. ARRAYLIST (Stepped Liquid-Glass / Crisp Dark-Glass + White Right Bar)
    // =========================================================================
    private fun renderArrayList(ctx: GuiGraphicsExtractor, style: Preset, hudW: Float, dt: Float) {
        val isLiquid = style == Preset.LIQUID_GLASS
        val fontSize = if (isLiquid) 17.5f else 18.5f
        val rowH = if (isLiquid) 23.5f else 29f
        val padLeft = if (isLiquid) 8f else 11f
        val padRight = if (isLiquid) 9f else 13f
        val showTags = ArrayListGroup.showTags
        val hideRender = ArrayListGroup.hideRender
        val chinese = UiLocalization.isChinese

        for (entry in arrayEntries.values) {
            entry.active = false
        }

        for (m in ModuleManager) {
            if (!m.enabled || m.hidden) continue
            if (hideRender && m.category == ModuleCategories.RENDER) continue
            val entry = arrayEntries.getOrPut(m) { ArrayListEntry(m) }
            entry.active = true
            entry.nameStr = UiLocalization.moduleName(m.name)
            val rawTag = if (showTags) m.tag else null
            val formattedTag = rawTag?.takeIf { it.isNotBlank() }?.let {
                if (chinese) UiLocalization.displayName(it) else it
            }
            entry.tagStr = if (!formattedTag.isNullOrEmpty()) " $formattedTag" else ""
            entry.nameW = UiDraw.measureText(entry.nameStr, fontSize, UiFontWeight.SEMIBOLD)
            entry.tagW = if (entry.tagStr.isNotEmpty()) UiDraw.measureText(entry.tagStr, fontSize, UiFontWeight.MEDIUM) else 0f
            entry.totalW = entry.nameW + entry.tagW
        }

        activeArrayRows.clear()
        visibleArrayRows.clear()
        val iter = arrayEntries.values.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            val targetSlide = if (e.active) 1f else 0f
            e.slide = UiAnimation.expLerp(e.slide, targetSlide, 14f, dt)
            if (!e.active && e.slide < 0.015f) {
                iter.remove()
                continue
            }
            if (e.active) activeArrayRows.add(e)
            visibleArrayRows.add(e)
        }

        activeArrayRows.sortWith { a, b -> b.totalW.compareTo(a.totalW) }
        visibleArrayRows.sortWith { a, b -> b.totalW.compareTo(a.totalW) }

        val rightEdge = hudW - ArrayListGroup.offsetX
        val startY = ArrayListGroup.offsetY
        val lh = UiDraw.lineHeight(fontSize, UiFontWeight.SEMIBOLD)

        var activeIndex = 0
        for (i in visibleArrayRows.indices) {
            val e = visibleArrayRows[i]
            val targetY = startY + activeIndex * rowH
            if (e.active) activeIndex++
            e.animY = if (e.animY.isNaN()) targetY else UiAnimation.expLerp(e.animY, targetY, 15f, dt)

            val alpha = e.slide.coerceIn(0f, 1f)
            val rowW = padLeft + e.totalW + padRight
            val slideOffset = (1f - alpha) * (rowW + 24f)
            val rx = rightEdge - rowW + slideOffset
            val ry = e.animY

            when (style) {
                Preset.LIQUID_GLASS -> {
                    // Exact `video2.mp4` (`k001_array` / `k004_array`): seamless borderless frosted stepped glass
                    // with zero per-row seams, zero chunky white bar, vertical ice-blue wave module names & crisp white tags.
                    PharosHudSurface.drawLiquidArrayRow(
                        ctx, rx, ry, rowW, rowH + 0.5f,
                        tintRgb = 0x182436,
                        opacity = 0.84f * alpha,
                        frostTintStrength = 0.82f,
                        rightSheenStrength = 0.85f,
                    )

                    val waveMix = 0.5f + 0.5f * sin(timeSec * 1.9f - i * 0.36f)
                    val nameCol = lerpRgb(0xFFA6C8F2.toInt(), 0xFF6688B4.toInt(), waveMix, alpha)
                    val tagCol = ARGB.color((alpha * 246f).toInt(), 240, 245, 252)
                    val ty = ry + (rowH - lh) * 0.5f
                    UiDraw.drawText(ctx, e.nameStr, rx + padLeft, ty, fontSize, nameCol, UiFontWeight.SEMIBOLD, shadow = true)
                    if (e.tagStr.isNotEmpty()) {
                        UiDraw.drawText(ctx, e.tagStr, rx + padLeft + e.nameW, ty, fontSize, tagCol, UiFontWeight.MEDIUM, shadow = true)
                    }
                }
                Preset.DARK_GLASS -> {
                    PharosHudSurface.drawDarkFrostedCard(
                        ctx, rx, ry, rowW, rowH + 0.5f,
                        radius = 4f,
                        opacity = 0.72f * alpha,
                        frostStrength = 0.76f,
                        rimStrength = 0.12f,
                        shadowSpread = 3f,
                    )
                    // Crisp glowing 2.5px pure-white continuous vertical right edge bar (exact p2_arraylist.png!)
                    val barGlow = ARGB.color((alpha * 62f).toInt(), 255, 255, 255)
                    val barCore = ARGB.color((alpha * 255f).toInt(), 255, 255, 255)
                    UiDraw.fillBox(ctx, rx + rowW - 5.5f, ry, 6.0f, rowH + 0.5f, barGlow)
                    UiDraw.fillBox(ctx, rx + rowW - 2.5f, ry, 2.5f, rowH + 0.5f, barCore)

                    val nameCol = ARGB.color((alpha * 255f).toInt(), 255, 255, 255)
                    val tagCol = ARGB.color((alpha * 235f).toInt(), 176, 182, 194)
                    val ty = ry + (rowH - lh) * 0.5f
                    UiDraw.drawText(ctx, e.nameStr, rx + padLeft, ty, fontSize, nameCol, UiFontWeight.BOLD, shadow = true)
                    if (e.tagStr.isNotEmpty()) {
                        UiDraw.drawText(ctx, e.tagStr, rx + padLeft + e.nameW, ty, fontSize, tagCol, UiFontWeight.MEDIUM, shadow = true)
                    }
                }
                Preset.CLASSIC -> {
                    UiDraw.fillBox(ctx, rx, ry, rowW, rowH + 0.5f, ARGB.color((alpha * 170f).toInt(), 10, 12, 15))
                    val waveMix = 0.5f + 0.5f * sin(timeSec * 2.6f - i * 0.34f)
                    val rowAccent = lerpRgb(accentColor.argb, 0xFF38E8C6.toInt(), waveMix, alpha)
                    UiDraw.fillBox(ctx, rx + rowW - 3f, ry, 3f, rowH + 0.5f, rowAccent)

                    val tagCol = ARGB.color((alpha * 215f).toInt(), 184, 192, 204)
                    val ty = ry + (rowH - lh) * 0.5f
                    UiDraw.drawText(ctx, e.nameStr, rx + padLeft, ty, fontSize, rowAccent, UiFontWeight.SEMIBOLD, shadow = true)
                    if (e.tagStr.isNotEmpty()) {
                        UiDraw.drawText(ctx, e.tagStr, rx + padLeft + e.nameW, ty, fontSize, tagCol, UiFontWeight.REGULAR, shadow = true)
                    }
                }
            }
        }

        lastArrayListBottomY = startY + activeIndex * rowH
    }

    // =========================================================================
    // 3. TARGETHUD (Signature Liquid-Glass Wave / Dark Glass / Classic Armor)
    // =========================================================================
    private fun resolveActiveTarget(): LivingEntity? {
        val now = System.currentTimeMillis()
        val auraTarget = if (ModuleKillAura.running) ModuleKillAura.targetTracker.target else null
        if (auraTarget != null && auraTarget.isAlive) {
            if (currentTarget !== auraTarget) {
                targetPrevHp = auraTarget.health + auraTarget.absorptionAmount
            }
            currentTarget = auraTarget
            lastTargetMs = now
            return auraTarget
        }
        val cached = currentTarget
        if (cached != null && cached.isAlive && now - lastTargetMs <= 2000L) {
            return cached
        }
        if (TargetHudGroup.previewWhenIdle) {
            return mc.player
        }
        return null
    }

    private fun renderTargetHud(
        ctx: GuiGraphicsExtractor,
        style: Preset,
        hudW: Float,
        hudH: Float,
        tickDelta: Float,
        dt: Float,
    ) {
        val target = resolveActiveTarget()
        val showTarget = target != null
        targetPopAnim = UiAnimation.expLerp(targetPopAnim, if (showTarget) 1f else 0f, if (showTarget) 14f else 11f, dt)
        targetSloshEnergy = UiAnimation.expLerp(targetSloshEnergy, 0f, 3.4f, dt)
        targetHurtShake = UiAnimation.expLerp(targetHurtShake, 0f, 11f, dt)

        val entity = target ?: currentTarget ?: return
        if (targetPopAnim <= 0.015f) return

        val hp = entity.health.coerceAtLeast(0f)
        val absorption = entity.absorptionAmount.coerceAtLeast(0f)
        val totalHp = hp + absorption
        val maxHp = max(1f, entity.maxHealth + absorption)
        val hpRatio = (totalHp / maxHp).coerceIn(0f, 1f)

        if (targetPrevHp >= 0f && totalHp < targetPrevHp - 0.1f) {
            targetSloshEnergy = min(1.0f, targetSloshEnergy + 0.72f)
            targetHurtShake = 1.0f
        }
        targetPrevHp = totalHp

        targetHpAnim = UiAnimation.expLerp(targetHpAnim, hpRatio, 9.5f, dt)
        val activeSlosh = (0.24f + targetSloshEnergy * 0.76f + abs(hpRatio - targetHpAnim) * 2.2f).coerceIn(0.18f, 1.0f)

        val name = entity.name.string
        val hpText = formatOneDecimal(totalHp)
        val distMeters = mc.player?.let { p ->
            if (entity === p) 0.0f else p.distanceTo(entity)
        } ?: 0f
        val distText = "${formatOneDecimal(distMeters)} m"

        // Compute dimensions per preset
        val cardW: Float
        val cardH: Float
        if (style == Preset.CLASSIC) {
            val nameW = UiDraw.measureText(name, 20f, UiFontWeight.BOLD)
            cardW = max(254f, 84f + nameW + 24f)
            cardH = 98f
        } else {
            val nameW = UiDraw.measureText(name, 23f, UiFontWeight.SEMIBOLD)
            val subW = UiDraw.measureText("$hpText HP  ·  $distText", 16.5f, UiFontWeight.MEDIUM)
            cardW = max(238f, 18f + 56f + 16f + max(nameW, subW) + 24f)
            cardH = 88f
        }

        // Compute position (FollowTarget 3D->2D projection beside target OR anchored offset)
        var destX = hudW * 0.5f + TargetHudGroup.offsetX
        var destY = hudH * 0.5f - cardH * 0.5f + TargetHudGroup.offsetY

        if (TargetHudGroup.followTarget && entity !== mc.player) {
            val ex = Mth.lerp(tickDelta.toDouble(), entity.xo, entity.x)
            val ey = Mth.lerp(tickDelta.toDouble(), entity.yo, entity.y) + entity.bbHeight * 0.56
            val ez = Mth.lerp(tickDelta.toDouble(), entity.zo, entity.z)
            val projected = WorldToScreen.calculateScreenPos(Vec3(ex, ey, ez))
            if (projected != null) {
                val sx = projected.x * HudComponentManager.WEB_HUD_BASE_SCALE + 42f
                val sy = projected.y * HudComponentManager.WEB_HUD_BASE_SCALE - cardH * 0.5f
                destX = sx.coerceIn(24f, hudW - cardW - 24f)
                destY = sy.coerceIn(24f, hudH - cardH - 24f)
            }
        }

        if (targetScreenX.isNaN()) {
            targetScreenX = destX
            targetScreenY = destY
        } else {
            targetScreenX = UiAnimation.expLerp(targetScreenX, destX, 16f, dt)
            targetScreenY = UiAnimation.expLerp(targetScreenY, destY, 16f, dt)
        }

        val alpha = targetPopAnim.coerceIn(0f, 1f)
        val scalePop = 0.86f + 0.14f * alpha
        val cx = targetScreenX + cardW * 0.5f
        val cy = targetScreenY + cardH * 0.5f

        ctx.pose().pushMatrix()
        ctx.pose().translate(cx, cy)
        ctx.pose().scale(scalePop, scalePop)
        ctx.pose().translate(-cardW * 0.5f, -cardH * 0.5f)

        val skinTex = when (entity) {
            is AbstractClientPlayer -> entity.skin.body().texturePath()
            is Player -> DefaultPlayerSkin.get(entity.uuid).body().texturePath()
            else -> DefaultPlayerSkin.getDefaultTexture()
        }
        val hurtFactor = max((entity.hurtTime / 10f).coerceIn(0f, 1f), targetHurtShake * 0.45f)
        val shakeX = sin(timeSec * 52f) * targetHurtShake * 3.2f
        val faceTint = ARGB.color(
            (alpha * 255f).toInt(),
            255,
            (255f * (1f - 0.42f * hurtFactor)).toInt(),
            (255f * (1f - 0.42f * hurtFactor)).toInt(),
        )

        when (style) {
            Preset.LIQUID_GLASS -> {
                val radius = 22f
                PharosHudSurface.drawLiquidGlassWaveCard(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    fillRatio = targetHpAnim,
                    sloshAmp = max(activeSlosh, 0.55f),
                    wavePhase01 = (timeSec * 0.42f) % 1f,
                    tintRgb = 0x162436,
                    opacity = alpha,
                    shadowSpread = 11f,
                )

                // Rounded-square player head avatar on left (`56x56`, radius `12px`)
                val avatarSz = 56f
                val ax = 16f + shakeX
                val ay = (cardH - avatarSz) * 0.5f
                drawPlayerFace(ctx, skinTex, ax, ay, avatarSz, 12f, faceTint)

                val tx = 16f + avatarSz + 16f
                val nameCol = ARGB.color((alpha * 255f).toInt(), 255, 255, 255)
                val hpCol = ARGB.color((alpha * 255f).toInt(), 250, 253, 255)
                val metaCol = ARGB.color((alpha * 200f).toInt(), 210, 222, 238)

                UiDraw.drawText(ctx, name, tx, 17f, 23f, nameCol, UiFontWeight.SEMIBOLD, shadow = true)
                var sx = tx
                sx += UiDraw.drawText(ctx, hpText, sx, 49f, 17.5f, hpCol, UiFontWeight.SEMIBOLD, shadow = true)
                sx += UiDraw.drawText(ctx, " HP  ·  ", sx, 50.5f, 15.5f, metaCol, UiFontWeight.REGULAR, shadow = true)
                UiDraw.drawText(ctx, distText, sx, 50f, 16.5f, hpCol, UiFontWeight.MEDIUM, shadow = true)
            }
            Preset.DARK_GLASS -> {
                val radius = 22f
                PharosHudSurface.drawDarkFrostedCard(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    opacity = 0.92f * alpha,
                    frostStrength = 0.70f,
                    rimStrength = 0.72f,
                    shadowSpread = 11f,
                )
                // Smooth dark-glass inner HP progress fill along bottom edge
                val barX = 16f
                val barW = cardW - 32f
                val barY = cardH - 11f
                UiDraw.fillBox(ctx, barX, barY, barW, 3.6f, ARGB.color((alpha * 48f).toInt(), 255, 255, 255), radius = 1.8f)
                UiDraw.fillBox(ctx, barX, barY, barW * targetHpAnim, 3.6f, ARGB.color((alpha * 235f).toInt(), 245, 249, 255), radius = 1.8f)

                // Traveling glowing white corner highlight arc
                PharosHudSurface.drawTravelingCornerArc(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    angle01 = (timeSec * 0.22f) % 1f,
                    arcSpan01 = 0.20f,
                    strokeWidth01 = 0.34f,
                    argb = ARGB.color((alpha * 230f).toInt(), 255, 255, 255),
                )

                val avatarSz = 52f
                val ax = 16f + shakeX
                val ay = 14f
                drawPlayerFace(ctx, skinTex, ax, ay, avatarSz, 11f, faceTint)

                val tx = 16f + avatarSz + 15f
                val nameCol = ARGB.color((alpha * 255f).toInt(), 255, 255, 255)
                val metaCol = ARGB.color((alpha * 190f).toInt(), 190, 198, 214)

                UiDraw.drawText(ctx, name, tx, 15f, 22f, nameCol, UiFontWeight.SEMIBOLD)
                var sx = tx
                sx += UiDraw.drawText(ctx, hpText, sx, 44f, 17f, nameCol, UiFontWeight.SEMIBOLD)
                sx += UiDraw.drawText(ctx, " HP  ·  ", sx, 45.5f, 15f, metaCol, UiFontWeight.REGULAR)
                UiDraw.drawText(ctx, distText, sx, 45f, 16f, nameCol, UiFontWeight.MEDIUM)
            }
            Preset.CLASSIC -> {
                // Exact `p3_target_b.png` Classic layout (`goose2003` + bright green bar + centered HP + armor row)
                PharosHudSurface.drawClassicCard(ctx, 0f, 0f, cardW, cardH, radius = 4f, opacity = 0.90f * alpha, shadowSpread = 10f)

                val avatarSz = 62f
                drawPlayerFace(ctx, skinTex, 12f + shakeX, 18f, avatarSz, 4f, faceTint)

                val ix = 86f
                val rightPad = 14f
                val barW = cardW - ix - rightPad
                val barH = 22f
                val barY = 36f

                UiDraw.drawText(ctx, name, ix, 10f, 20f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.BOLD)

                // Vivid bright green health bar with centered numeric HP (`20.0`) inside
                UiDraw.fillBox(ctx, ix, barY, barW, barH, ARGB.color((alpha * 150f).toInt(), 24, 30, 26), radius = 2f)
                val barColor = if (targetHpAnim > 0.35f) {
                    ARGB.color((alpha * 255f).toInt(), 12, 232, 34)
                } else {
                    ARGB.color((alpha * 255f).toInt(), 238, 68, 48)
                }
                UiDraw.fillBox(ctx, ix, barY, barW * targetHpAnim, barH, barColor, radius = 2f)

                val hpLabelW = UiDraw.measureText(hpText, 16f, UiFontWeight.BOLD)
                val hpLabelH = UiDraw.lineHeight(16f, UiFontWeight.BOLD)
                UiDraw.drawText(
                    ctx, hpText,
                    ix + (barW - hpLabelW) * 0.5f,
                    barY + (barH - hpLabelH) * 0.5f,
                    16f,
                    ARGB.color((alpha * 235f).toInt(), 20, 42, 22),
                    UiFontWeight.BOLD,
                )

                // Target equipped armor items rendered cleanly right below the green bar
                val armorSlots = arrayOf(
                    entity.getItemBySlot(EquipmentSlot.HEAD),
                    entity.getItemBySlot(EquipmentSlot.CHEST),
                    entity.getItemBySlot(EquipmentSlot.LEGS),
                    entity.getItemBySlot(EquipmentSlot.FEET),
                )
                var armorX = ix
                for (stack in armorSlots) {
                    if (!stack.isEmpty) {
                        UiDraw.drawItemStackView(ctx, stack, armorX, 64f, sizePx = 26f)
                        armorX += 34f
                    }
                }
            }
        }

        ctx.pose().popMatrix()
    }

    private fun drawPlayerFace(
        ctx: GuiGraphicsExtractor,
        skinTex: net.minecraft.resources.Identifier,
        x: Float,
        y: Float,
        size: Float,
        radius: Float,
        tint: Int,
    ) {
        UiDraw.drawRoundedTexture(
            ctx, skinTex, x, y, size, size, radius,
            u0 = 8f / 64f, v0 = 8f / 64f, u1 = 16f / 64f, v1 = 16f / 64f, argb = tint,
        )
        UiDraw.drawRoundedTexture(
            ctx, skinTex, x, y, size, size, radius,
            u0 = 40f / 64f, v0 = 8f / 64f, u1 = 48f / 64f, v1 = 16f / 64f, argb = tint,
        )
    }

    // =========================================================================
    // 4. SCAFFOLD / BLOCKS COUNTER (Liquid Wave / Flowing Sine-Wave + Corner Arc)
    // =========================================================================
    private fun countInventoryBlocks(): Pair<Int, ItemStack?> {
        val player = mc.player ?: return 0 to null
        var total = 0
        var firstStack: ItemStack? = null
        val held = player.mainHandItem
        if (!held.isEmpty && held.item is BlockItem) {
            firstStack = held
        }
        val inv = player.inventory
        val items = inv.nonEquipmentItems
        for (i in 0 until items.size) {
            val st = items[i]
            if (!st.isEmpty && st.item is BlockItem) {
                total += st.count
                if (firstStack == null) firstStack = st
            }
        }
        return total to firstStack
    }

    private fun renderBlocksCounter(
        ctx: GuiGraphicsExtractor,
        style: Preset,
        hudW: Float,
        hudH: Float,
        dt: Float,
    ) {
        val player = mc.player ?: return
        val scaffoldOn = ModuleScaffold.running
        val holdingBlock = !player.mainHandItem.isEmpty && player.mainHandItem.item is BlockItem
        val shouldShow = BlocksGroup.alwaysShow || scaffoldOn || (BlocksGroup.showWhenHoldingBlock && holdingBlock)

        blocksPopAnim = UiAnimation.expLerp(blocksPopAnim, if (shouldShow) 1f else 0f, if (shouldShow) 14f else 10f, dt)
        blocksSloshEnergy = UiAnimation.expLerp(blocksSloshEnergy, 0f, 3.6f, dt)
        if (blocksPopAnim <= 0.015f) return

        val (invBlocks, invStack) = countInventoryBlocks()
        val count = if (scaffoldOn && scaffoldEventCount != null) scaffoldEventCount!! else invBlocks
        val iconStack = (if (scaffoldOn) scaffoldBlock?.asItem()?.defaultInstance?.takeIf { !it.isEmpty } else null) ?: invStack

        if (prevBlockCount >= 0 && count != prevBlockCount) {
            blocksSloshEnergy = min(1f, blocksSloshEnergy + 0.55f)
        }
        prevBlockCount = count

        val refMax = max(1, BlocksGroup.maxStackRef)
        val pctRatio = (count.toFloat() / refMax.toFloat()).coerceIn(0f, 1f)
        blocksFillAnim = UiAnimation.expLerp(blocksFillAnim, pctRatio, 10f, dt)
        val pctInt = (blocksFillAnim * 100f).toInt().coerceIn(0, 100)
        val bpsStr = "${formatOneDecimal(smoothedBps)} BPS"

        val alpha = blocksPopAnim.coerceIn(0f, 1f)
        val scalePop = 0.88f + 0.12f * alpha

        when (style) {
            Preset.LIQUID_GLASS -> {
                // Exact `p1_bottom_hud.png` (`20 Blocks` / `12.0 BPS · 50%` + block icon + liquid wave meniscus!)
                val cardW = 248f
                val cardH = 74f
                val cx = hudW * 0.5f
                val cy = hudH - BlocksGroup.offsetY - cardH * 0.5f

                ctx.pose().pushMatrix()
                ctx.pose().translate(cx, cy)
                ctx.pose().scale(scalePop, scalePop)
                ctx.pose().translate(-cardW * 0.5f, -cardH * 0.5f)

                PharosHudSurface.drawLiquidGlassWaveCard(
                    ctx, 0f, 0f, cardW, cardH,
                    radius = 18f,
                    fillRatio = blocksFillAnim,
                    sloshAmp = (0.48f + blocksSloshEnergy * 0.50f).coerceIn(0.48f, 1f),
                    wavePhase01 = (timeSec * 0.40f) % 1f,
                    tintRgb = 0x182538,
                    opacity = alpha,
                    shadowSpread = 10f,
                )

                val iconSz = 38f
                if (iconStack != null && !iconStack.isEmpty) {
                    UiDraw.drawItemStackView(ctx, iconStack, 18f, (cardH - iconSz) * 0.5f, sizePx = iconSz, overrideCountText = "")
                }

                val tx = 68f
                val countStr = count.toString()
                val cw = UiDraw.drawText(ctx, countStr, tx, 13f, 24f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.BOLD, shadow = true)
                UiDraw.drawText(ctx, " Blocks", tx + cw, 17f, 18f, ARGB.color((alpha * 225f).toInt(), 228, 236, 248), UiFontWeight.MEDIUM, shadow = true)
                UiDraw.drawText(
                    ctx, "$bpsStr · $pctInt%", tx, 45f, 14.5f,
                    ARGB.color((alpha * 215f).toInt(), 218, 228, 244), UiFontWeight.MEDIUM, shadow = true,
                )

                ctx.pose().popMatrix()
            }
            Preset.DARK_GLASS -> {
                // Exact `f07` & `p2_target_a.png` (`Blocks` / `148`, `0.0 BPS` / `100% remaining`,
                // animated flowing sine-wave `~~~~` + traveling white corner arc!)
                val cardW = 286f
                val cardH = 92f
                val radius = 20f
                val cx = hudW * 0.5f
                val cy = hudH - BlocksGroup.offsetY - cardH * 0.5f

                ctx.pose().pushMatrix()
                ctx.pose().translate(cx, cy)
                ctx.pose().scale(scalePop, scalePop)
                ctx.pose().translate(-cardW * 0.5f, -cardH * 0.5f)

                PharosHudSurface.drawDarkFrostedCard(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    opacity = 0.92f * alpha,
                    frostStrength = 0.74f,
                    rimStrength = 0.55f,
                    shadowSpread = 12f,
                )

                // Traveling luminous white corner arc around rounded perimeter!
                PharosHudSurface.drawTravelingCornerArc(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    angle01 = (timeSec * 0.24f) % 1f,
                    arcSpan01 = 0.19f,
                    strokeWidth01 = 0.36f,
                    argb = ARGB.color((alpha * 245f).toInt(), 255, 255, 255),
                )

                val padX = 20f
                val titleCol = ARGB.color((alpha * 250f).toInt(), 252, 254, 255)
                val subCol = ARGB.color((alpha * 205f).toInt(), 202, 210, 224)

                UiDraw.drawText(ctx, UiLocalization.text("Blocks", "方块"), padX, 14f, 18f, titleCol, UiFontWeight.SEMIBOLD)
                val countStr = count.toString()
                val cw = UiDraw.measureText(countStr, 20f, UiFontWeight.BOLD)
                UiDraw.drawText(ctx, countStr, cardW - padX - cw, 13f, 20f, titleCol, UiFontWeight.BOLD)

                UiDraw.drawText(ctx, bpsStr, padX, 41f, 14.5f, subCol, UiFontWeight.MEDIUM)
                val remStr = "$pctInt% remaining"
                val rw = UiDraw.measureText(remStr, 13.5f, UiFontWeight.REGULAR)
                UiDraw.drawText(ctx, remStr, cardW - padX - rw, 42f, 13.5f, subCol, UiFontWeight.REGULAR)

                // Animated flowing sine-wave progress bar (`~~~~`) with glowing white tip dot
                PharosHudSurface.drawAnimatedSineWaveBar(
                    ctx,
                    x = padX,
                    y = cardH - 17f,
                    w = cardW - padX * 2f,
                    fillRatio = blocksFillAnim,
                    timeSec = timeSec,
                    amplitudePx = 3.0f,
                    alpha = alpha,
                    waveColorRgb = 0xFFFFFF,
                )

                ctx.pose().popMatrix()
            }
            Preset.CLASSIC -> {
                // Exact `p3_target_a.png` (runner badge + `Blocks` + count + clean bar + emerald corner arc!)
                val cardW = 264f
                val cardH = 74f
                val radius = 16f
                val cx = hudW * 0.5f
                val cy = hudH - BlocksGroup.offsetY - cardH * 0.5f

                ctx.pose().pushMatrix()
                ctx.pose().translate(cx, cy)
                ctx.pose().scale(scalePop, scalePop)
                ctx.pose().translate(-cardW * 0.5f, -cardH * 0.5f)

                PharosHudSurface.drawDarkFrostedCard(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    opacity = 0.84f * alpha,
                    frostStrength = 0.66f,
                    rimStrength = 0.35f,
                    shadowSpread = 10f,
                )

                val emerald = ARGB.color((alpha * 245f).toInt(), accentColor.r, accentColor.g, accentColor.b)
                PharosHudSurface.drawTravelingCornerArc(
                    ctx, 0f, 0f, cardW, cardH, radius,
                    angle01 = (timeSec * 0.22f) % 1f,
                    arcSpan01 = 0.18f,
                    strokeWidth01 = 0.38f,
                    argb = emerald,
                )

                PharosHudSurface.drawRunnerBadge(ctx, 14f, (cardH - 42f) * 0.5f, 42f, alpha)

                val tx = 68f
                val rightPad = 18f
                UiDraw.drawText(ctx, "Blocks", tx, 15f, 17f, ARGB.color((alpha * 245f).toInt(), 245, 248, 255), UiFontWeight.MEDIUM)
                val countStr = count.toString()
                val cw = UiDraw.measureText(countStr, 20f, UiFontWeight.BOLD)
                UiDraw.drawText(ctx, countStr, cardW - rightPad - cw, 13f, 20f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.BOLD)

                val barW = cardW - tx - rightPad
                UiDraw.fillBox(ctx, tx, cardH - 22f, barW, 5f, ARGB.color((alpha * 60f).toInt(), 255, 255, 255), radius = 2.5f)
                UiDraw.fillBox(ctx, tx, cardH - 22f, barW * blocksFillAnim, 5f, emerald, radius = 2.5f)

                ctx.pose().popMatrix()
            }
        }
    }

    // =========================================================================
    // 5. POTION EFFECTS (Liquid Wave Pill / Dark Glowing Circular Countdown Rings)
    // =========================================================================
    private fun renderPotions(ctx: GuiGraphicsExtractor, style: Preset, dt: Float) {
        val effects = mc.player?.activeEffects?.toList().orEmpty()
        if (effects.isEmpty()) {
            potionAnims.clear()
            return
        }

        val x = PotionsGroup.offsetX
        val baseY = PotionsGroup.offsetY
        val pillH = 54f
        val gap = 10f

        for (idx in effects.indices) {
            val inst = effects[idx]
            val effect = inst.effect.value()
            val key = effect.descriptionId
            val anim = potionAnims.getOrPut(key) {
                PotionAnim(slide = 0f, animY = baseY + idx * (pillH + gap), maxDurationTicks = max(1, inst.duration))
            }
            anim.lastSeenFrame = frameCounter
            if (inst.duration > anim.maxDurationTicks) {
                anim.maxDurationTicks = inst.duration
            }
            anim.slide = UiAnimation.expLerp(anim.slide, 1f, 13f, dt)
            val targetY = baseY + idx * (pillH + gap)
            anim.animY = UiAnimation.expLerp(anim.animY, targetY, 14f, dt)

            val alpha = anim.slide.coerceIn(0f, 1f)
            val slideX = (1f - alpha) * -90f
            val px = x + slideX
            val py = anim.animY

            val rawName = UiLocalization.effectName(effect.displayName.string)
            val label = if (inst.amplifier > 0) "$rawName ${toRoman(inst.amplifier + 1)}" else rawName
            val infinite = inst.isInfiniteDuration || inst.duration < 0
            val durStr = if (infinite) "∞" else formatDuration(inst.duration)
            val progress = if (infinite) 1.0f else (inst.duration.toFloat() / max(1, anim.maxDurationTicks).toFloat()).coerceIn(0f, 1f)
            val effectRgb = effect.color and 0x00FFFFFF

            val nameW = UiDraw.measureText(label, 19f, UiFontWeight.SEMIBOLD)
            val durW = UiDraw.measureText(durStr, 17f, UiFontWeight.MEDIUM)

            when (style) {
                Preset.LIQUID_GLASS -> {
                    // Exact `p1_top_left_music.png` (`Saturation` frosted glass pill + 3-bar wavy icon + right meniscus!)
                    val pillW = max(176f, 20f + 26f + 14f + nameW + (if (infinite) 24f else 18f + durW + 18f))
                    PharosHudSurface.drawLiquidGlassWaveCard(
                        ctx, px, py, pillW, pillH,
                        radius = 15f,
                        fillRatio = if (infinite) 1.0f else progress,
                        sloshAmp = if (infinite) 0.78f else 0.35f,
                        wavePhase01 = (timeSec * 0.45f + idx * 0.2f) % 1f,
                        tintRgb = 0x1C283C,
                        opacity = 0.94f * alpha,
                        shadowSpread = 8f,
                    )

                    val iconRgb = brightenForGlow(effectRgb)
                    val iconCol = ARGB.color((alpha * 245f).toInt(), (iconRgb shr 16) and 0xFF, (iconRgb shr 8) and 0xFF, iconRgb and 0xFF)
                    PharosHudSurface.drawWavyThreeBarIcon(ctx, px + 30f, py + pillH * 0.5f, 22f, timeSec + idx, iconCol)

                    val lh = UiDraw.lineHeight(19f, UiFontWeight.SEMIBOLD)
                    UiDraw.drawText(
                        ctx, label, px + 56f, py + (pillH - lh) * 0.5f,
                        19f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.SEMIBOLD, shadow = true,
                    )
                    if (!infinite) {
                        val dlh = UiDraw.lineHeight(16.5f, UiFontWeight.MEDIUM)
                        UiDraw.drawText(
                            ctx, durStr, px + pillW - 18f - durW, py + (pillH - dlh) * 0.5f,
                            16.5f, ARGB.color((alpha * 225f).toInt(), 226, 236, 248), UiFontWeight.MEDIUM, shadow = true,
                        )
                    }
                }
                Preset.DARK_GLASS -> {
                    // Exact `p2_potion_multi.png` (dark frosted pill + glowing colored circular countdown ring + ambient left glow!)
                    val pillW = max(214f, 18f + 34f + 16f + nameW + 22f + durW + 20f)
                    val glowRgb = brightenForGlow(effectRgb)
                    PharosHudSurface.drawDarkFrostedCard(
                        ctx, px, py, pillW, pillH,
                        radius = 15f,
                        opacity = 0.92f * alpha,
                        frostStrength = 0.74f,
                        leftGlowRgb = glowRgb,
                        leftGlowStrength = 0.85f,
                        rimStrength = 0.42f,
                        shadowSpread = 10f,
                    )

                    val ringArgb = ARGB.color((alpha * 255f).toInt(), (glowRgb shr 16) and 0xFF, (glowRgb shr 8) and 0xFF, glowRgb and 0xFF)
                    PharosHudSurface.drawGlowingRing(
                        ctx,
                        cx = px + 34f,
                        cy = py + pillH * 0.5f,
                        diameter = 34f,
                        startAngle01 = 0f,
                        sweep01 = progress,
                        thickness01 = 0.36f,
                        argb = ringArgb,
                        drawCenterDot = false,
                    )

                    val lh = UiDraw.lineHeight(19f, UiFontWeight.SEMIBOLD)
                    UiDraw.drawText(
                        ctx, label, px + 64f, py + (pillH - lh) * 0.5f,
                        19f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.SEMIBOLD,
                    )
                    val dlh = UiDraw.lineHeight(17f, UiFontWeight.MEDIUM)
                    UiDraw.drawText(
                        ctx, durStr, px + pillW - 18f - durW, py + (pillH - dlh) * 0.5f,
                        17f, ARGB.color((alpha * 225f).toInt(), 218, 224, 236), UiFontWeight.MEDIUM,
                    )
                }
                Preset.CLASSIC -> {
                    val pillW = max(196f, 16f + 12f + nameW + 18f + durW + 16f)
                    PharosHudSurface.drawClassicCard(ctx, px, py, pillW, pillH - 8f, radius = 6f, opacity = 0.88f * alpha)
                    val barArgb = ARGB.color((alpha * 255f).toInt(), (effectRgb shr 16) and 0xFF, (effectRgb shr 8) and 0xFF, effectRgb and 0xFF)
                    UiDraw.fillBox(ctx, px, py + 6f, 3.5f, pillH - 20f, barArgb, radius = 1.5f)

                    val lh = UiDraw.lineHeight(18f, UiFontWeight.SEMIBOLD)
                    UiDraw.drawText(ctx, label, px + 16f, py + (pillH - 8f - lh) * 0.5f, 18f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.SEMIBOLD)
                    UiDraw.drawText(ctx, durStr, px + pillW - 14f - durW, py + (pillH - 8f - lh) * 0.5f, 16.5f, ARGB.color((alpha * 230f).toInt(), 198, 206, 218), UiFontWeight.MONOSPACE)
                }
            }
        }

        potionAnims.values.removeIf { it.lastSeenFrame != frameCounter }
    }

    // =========================================================================
    // 6. NOTIFICATIONS (Animated Pulsing Enabled Ring & Rotating Disabled Spinner)
    // =========================================================================
    private fun renderNotifications(
        ctx: GuiGraphicsExtractor,
        style: Preset,
        hudW: Float,
        hudH: Float,
        dt: Float,
    ) {
        if (notifications.isEmpty()) return
        val now = System.currentTimeMillis()
        val lifeMs = (NotificationsGroup.durationSec * 1000f).toLong()
        val fadeMs = 360L

        notifications.removeIf { now - it.createdMs > lifeMs + fadeMs }
        if (notifications.isEmpty()) return

        val cardH = if (style == Preset.LIQUID_GLASS) 62f else 68f
        val gap = 10f
        val baseX = hudW - NotificationsGroup.offsetX
        val baseBottomY = hudH - NotificationsGroup.offsetY

        for (i in notifications.indices) {
            val n = notifications[i]
            val age = now - n.createdMs
            val exiting = age > lifeMs
            val remRatio = (1f - age.toFloat() / max(1L, lifeMs).toFloat()).coerceIn(0f, 1f)
            val targetSlide = if (exiting) 1f else 0f
            val targetAlpha = if (exiting) 0f else 1f
            n.slideX = UiAnimation.expLerp(n.slideX, targetSlide, 13f, dt)
            n.alpha = UiAnimation.expLerp(n.alpha, targetAlpha, 14f, dt)

            val titleW = UiDraw.measureText(n.title, 19f, UiFontWeight.SEMIBOLD)
            val subW = UiDraw.measureText(n.subtitle, 15f, UiFontWeight.REGULAR)
            val cardW = max(218f, 20f + 34f + 16f + max(titleW, subW) + 32f)

            val targetY = baseBottomY - (i + 1) * cardH - i * gap
            n.animY = if (n.animY.isNaN()) targetY + 18f else UiAnimation.expLerp(n.animY, targetY, 14f, dt)

            val alpha = n.alpha.coerceIn(0f, 1f)
            if (alpha <= 0.015f) continue

            val nx = baseX - cardW + n.slideX * (cardW + 32f)
            val ny = n.animY
            val radius = 16f

            val ringRgb = when (n.severity) {
                NotificationEvent.Severity.ENABLED -> if (style == Preset.CLASSIC) (accentColor.argb and 0xFFFFFF) else 0xFFFFFF
                NotificationEvent.Severity.DISABLED -> 0xE2E8F4
                NotificationEvent.Severity.SUCCESS -> 0x4CE88A
                NotificationEvent.Severity.ERROR -> 0xFF4F5E
                NotificationEvent.Severity.INFO -> 0x66B8FF
            }

            when (style) {
                Preset.LIQUID_GLASS -> {
                    // Exact `video2.mp4` (`k004_notif` / `k008_notif`): liquid countdown meniscus wave draining across the pill!
                    PharosHudSurface.drawLiquidGlassWaveCard(
                        ctx, nx, ny, cardW, cardH, radius,
                        fillRatio = remRatio.coerceIn(0.02f, 0.98f),
                        sloshAmp = 0.68f,
                        wavePhase01 = (timeSec * 0.55f + i * 0.22f) % 1f,
                        tintRgb = 0x1A2638,
                        opacity = 0.92f * alpha,
                        shadowSpread = 6f,
                    )
                }
                Preset.DARK_GLASS -> {
                    PharosHudSurface.drawDarkFrostedCard(
                        ctx, nx, ny, cardW, cardH, radius,
                        opacity = 0.92f * alpha,
                        frostStrength = 0.72f,
                        leftGlowRgb = ringRgb,
                        leftGlowStrength = 0.24f,
                        rimStrength = 0.65f,
                        shadowSpread = 10f,
                    )
                }
                Preset.CLASSIC -> {
                    PharosHudSurface.drawClassicCard(ctx, nx, ny, cardW, cardH, radius = 8f, opacity = 0.90f * alpha)
                }
            }

            // Left animated circular emblem matching `video2.mp4` (`k004_notif` & `k008_notif`)!
            val ringCol = ARGB.color((alpha * 250f).toInt(), (ringRgb shr 16) and 0xFF, (ringRgb shr 8) and 0xFF, ringRgb and 0xFF)
            val ringCx = nx + 34f
            val ringCy = ny + cardH * 0.5f

            when (n.severity) {
                NotificationEvent.Severity.ENABLED -> {
                    // Crisp luminous bullseye: glowing white ring + solid pulsing center dot
                    val pulse = 0.34f + 0.06f * sin(timeSec * 5.0f)
                    PharosHudSurface.drawGlowingRing(
                        ctx, ringCx, ringCy, diameter = 28f,
                        startAngle01 = 0f,
                        sweep01 = 1.0f,
                        thickness01 = pulse,
                        argb = ringCol,
                        drawCenterDot = true,
                    )
                }
                NotificationEvent.Severity.DISABLED -> {
                    // Exact `k004_notif.jpg`: TWO symmetric opposing 122-degree rotating arcs `( )`!
                    val rot = (timeSec * 0.72f) % 1f
                    PharosHudSurface.drawGlowingRing(
                        ctx, ringCx, ringCy, diameter = 28f,
                        startAngle01 = rot,
                        sweep01 = 0.34f,
                        thickness01 = 0.32f,
                        argb = ringCol,
                        drawCenterDot = false,
                    )
                    PharosHudSurface.drawGlowingRing(
                        ctx, ringCx, ringCy, diameter = 28f,
                        startAngle01 = (rot + 0.5f) % 1f,
                        sweep01 = 0.34f,
                        thickness01 = 0.32f,
                        argb = ringCol,
                        drawCenterDot = false,
                    )
                }
                else -> {
                    PharosHudSurface.drawGlowingRing(
                        ctx, ringCx, ringCy, diameter = 28f,
                        startAngle01 = 0f,
                        sweep01 = remRatio,
                        thickness01 = 0.34f,
                        argb = ringCol,
                        drawCenterDot = false,
                    )
                }
            }

            val tx = nx + 62f
            val titleY = ny + if (style == Preset.LIQUID_GLASS) 11f else 14f
            val subY = ny + if (style == Preset.LIQUID_GLASS) 35f else 39f
            UiDraw.drawText(ctx, n.title, tx, titleY, 19f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.SEMIBOLD, shadow = style == Preset.LIQUID_GLASS)
            UiDraw.drawText(ctx, n.subtitle, tx, subY, 14.5f, ARGB.color((alpha * 220f).toInt(), 210, 218, 232), UiFontWeight.REGULAR, shadow = style == Preset.LIQUID_GLASS)
        }
    }

    // =========================================================================
    // 7. ARMOR & HELD ITEM DOCK (Centered Compact Frosted Pill Above Hotbar)
    // =========================================================================
    private fun renderArmorDock(ctx: GuiGraphicsExtractor, style: Preset, hudW: Float, hudH: Float) {
        val player = mc.player ?: return
        val slots = ArrayList<ItemStack>(5)
        slots.add(player.getItemBySlot(EquipmentSlot.HEAD))
        slots.add(player.getItemBySlot(EquipmentSlot.CHEST))
        slots.add(player.getItemBySlot(EquipmentSlot.LEGS))
        slots.add(player.getItemBySlot(EquipmentSlot.FEET))
        if (ArmorDockGroup.includeHeldItem) {
            val main = player.mainHandItem
            if (!main.isEmpty) slots.add(main)
        }
        val visible = slots.filter { !it.isEmpty }
        if (visible.isEmpty()) return

        val itemSz = 30f
        val itemGap = 12f
        val padX = 16f
        val dockW = padX * 2f + visible.size * itemSz + max(0, visible.size - 1) * itemGap
        val dockH = 52f
        // Align neatly above the left half of hotbar (exact `p1_bottom_hud.png` & `p2_armor_bar.png` position!)
        val x = hudW * 0.5f - 182f
        val y = hudH - ArmorDockGroup.offsetY - dockH
        val radius = 16f

        when (style) {
            Preset.LIQUID_GLASS -> {
                PharosHudSurface.drawLiquidGlassWaveCard(
                    ctx, x, y, dockW, dockH, radius,
                    fillRatio = 1.0f,
                    sloshAmp = 0.16f,
                    wavePhase01 = (timeSec * 0.3f) % 1f,
                    tintRgb = 0x1A2738,
                    opacity = 0.90f,
                    shadowSpread = 8f,
                )
            }
            Preset.DARK_GLASS -> {
                PharosHudSurface.drawDarkFrostedCard(
                    ctx, x, y, dockW, dockH, radius,
                    opacity = 0.90f,
                    frostStrength = 0.72f,
                    rimStrength = 0.45f,
                    shadowSpread = 9f,
                )
            }
            Preset.CLASSIC -> {
                PharosHudSurface.drawClassicCard(ctx, x, y, dockW, dockH, radius = 8f, opacity = 0.88f)
            }
        }

        var ix = x + padX
        val iy = y + 7f
        for (stack in visible) {
            // Render clean item icon without duplicate built-in bar, then draw crisp Pharos durability bar right below
            val itemScale = itemSz / 16f
            ctx.pose().pushMatrix()
            ctx.pose().translate(ix, iy)
            ctx.pose().scale(itemScale, itemScale)
            ctx.item(stack, 0, 0)
            ctx.pose().popMatrix()

            val maxDmg = stack.maxDamage
            if (maxDmg > 0) {
                val remRatio = ((maxDmg - stack.damageValue).toFloat() / maxDmg.toFloat()).coerceIn(0f, 1f)
                val barW = itemSz - 2f
                val barH = 3.5f
                val bx = ix + 1f
                val by = y + dockH - 9f
                UiDraw.fillBox(ctx, bx, by, barW, barH, 0x80000000.toInt(), radius = 1.7f)
                val durCol = UiPalette.mapToColor(120f * remRatio)
                UiDraw.fillBox(ctx, bx, by, barW * remRatio, barH, durCol, radius = 1.7f)
            }
            ix += itemSz + itemGap
        }
    }

    // =========================================================================
    // 8. MUSIC & LYRICS CARD (Live ModuleMusic Cover + Progress + Synced Lyrics)
    // =========================================================================
    private fun renderMusicCard(ctx: GuiGraphicsExtractor, style: Preset, hudW: Float, dt: Float) {
        val song = MusicManager.current
        val shouldShow = song != null || MusicCardGroup.showIdlePreview
        musicAlphaAnim = UiAnimation.expLerp(musicAlphaAnim, if (shouldShow) 1f else 0f, 10f, dt)
        if (musicAlphaAnim <= 0.015f) return

        val title = song?.name?.ifBlank { "Now Playing" } ?: "Pharos Audio"
        val artist = song?.artist?.ifBlank { "LiquidBounce Music" } ?: "Ready to play"
        val posMs = if (song != null) MusicManager.positionMs().coerceAtLeast(0L) else 104_000L
        val durMs = if (song != null) MusicManager.durationMs().coerceAtLeast(1L) else 207_000L
        val targetProg = (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
        musicProgressAnim = UiAnimation.expLerp(musicProgressAnim, targetProg, 10f, dt)

        val liveLyric = if (MusicCardGroup.showLyrics) {
            if (song != null) MusicIsland.currentLyric() else "Playing in Liquid Glass HUD"
        } else {
            ""
        }
        if (liveLyric != lastLyricStr) {
            lastLyricStr = liveLyric
            lyricFadeAnim = 0f
        }
        lyricFadeAnim = UiAnimation.expLerp(lyricFadeAnim, 1f, 9f, dt)

        val hasLyric = liveLyric.isNotBlank()
        val cardW = 356f
        val cardH = if (hasLyric) 118f else 88f
        val x = (hudW - cardW) * 0.5f
        val y = MusicCardGroup.offsetY
        val radius = 18f
        val alpha = musicAlphaAnim.coerceIn(0f, 1f)

        when (style) {
            Preset.LIQUID_GLASS -> {
                PharosHudSurface.drawLiquidGlassWaveCard(
                    ctx, x, y, cardW, cardH, radius,
                    fillRatio = 1.0f,
                    sloshAmp = 0.20f,
                    wavePhase01 = (timeSec * 0.30f) % 1f,
                    tintRgb = 0x1A283C,
                    opacity = 0.94f * alpha,
                    shadowSpread = 10f,
                )
            }
            Preset.DARK_GLASS -> {
                PharosHudSurface.drawDarkFrostedCard(
                    ctx, x, y, cardW, cardH, radius,
                    opacity = 0.92f * alpha,
                    frostStrength = 0.72f,
                    rimStrength = 0.58f,
                    shadowSpread = 11f,
                )
            }
            Preset.CLASSIC -> {
                PharosHudSurface.drawClassicCard(ctx, x, y, cardW, cardH, radius = 10f, opacity = 0.90f * alpha)
            }
        }

        // Album cover artwork (`56x56` rounded square)
        val coverSz = 56f
        val coverX = x + 16f
        val coverY = y + 16f
        val coverId = song?.coverUrl?.takeIf { it.isNotBlank() }?.let { CoverCache.get(it, 12, 96) }
        if (coverId != null) {
            UiDraw.drawRoundedTexture(
                ctx, coverId, coverX, coverY, coverSz, coverSz, radius = 12f,
                argb = ARGB.color((alpha * 255f).toInt(), 255, 255, 255),
                pixelated = false,
            )
        } else {
            UiDraw.fillCssBox(
                ctx, coverX, coverY, coverSz, coverSz,
                12f, 12f, 12f, 12f,
                ARGB.color((alpha * 230f).toInt(), 42, 68, 108),
                ARGB.color((alpha * 230f).toInt(), 92, 134, 186),
                ARGB.color((alpha * 230f).toInt(), 28, 38, 62),
                ARGB.color((alpha * 230f).toInt(), 18, 24, 42),
            )
            PharosHudSurface.drawWavyThreeBarIcon(ctx, coverX + coverSz * 0.5f, coverY + coverSz * 0.5f, 22f, timeSec, ARGB.color((alpha * 235f).toInt(), 240, 248, 255))
        }

        val tx = coverX + coverSz + 14f
        val textMaxW = cardW - (tx - x) - 18f
        val clippedTitle = UiDraw.ellipsize(title, textMaxW, 18f, UiFontWeight.SEMIBOLD)
        val clippedArtist = UiDraw.ellipsize(artist, textMaxW, 14f, UiFontWeight.REGULAR)
        val timeText = "${formatMillis(posMs)} / ${formatMillis(durMs)}"

        UiDraw.drawText(ctx, clippedTitle, tx, y + 15f, 18f, ARGB.color((alpha * 255f).toInt(), 255, 255, 255), UiFontWeight.SEMIBOLD, shadow = true)
        UiDraw.drawText(ctx, clippedArtist, tx, y + 37f, 14f, ARGB.color((alpha * 205f).toInt(), 210, 220, 236), UiFontWeight.REGULAR)
        UiDraw.drawText(ctx, timeText, tx, y + 54f, 12.5f, ARGB.color((alpha * 185f).toInt(), 196, 208, 226), UiFontWeight.MONOSPACE)

        // Sleek glowing progress bar
        val barX = tx
        val barY = y + 73f
        val barW = textMaxW
        UiDraw.fillBox(ctx, barX, barY, barW, 3.2f, ARGB.color((alpha * 64f).toInt(), 255, 255, 255), radius = 1.6f)
        val progCol = when (style) {
            Preset.LIQUID_GLASS -> ARGB.color((alpha * 245f).toInt(), 156, 222, 255)
            Preset.DARK_GLASS -> ARGB.color((alpha * 245f).toInt(), 245, 250, 255)
            Preset.CLASSIC -> ARGB.color((alpha * 245f).toInt(), accentColor.r, accentColor.g, accentColor.b)
        }
        UiDraw.fillBox(ctx, barX, barY, barW * musicProgressAnim, 3.2f, progCol, radius = 1.6f)

        // Synced lyric line below
        if (hasLyric) {
            val lAlpha = (alpha * lyricFadeAnim).coerceIn(0f, 1f)
            val clippedLyric = UiDraw.ellipsize(liveLyric, cardW - 36f, 15.5f, UiFontWeight.MEDIUM)
            UiDraw.drawText(
                ctx, clippedLyric, x + 18f, y + 89f, 15.5f,
                ARGB.color((lAlpha * 245f).toInt(), 246, 250, 255),
                UiFontWeight.MEDIUM, shadow = true,
            )
        }
    }

    // =========================================================================
    // 9. SCOREBOARD (Matching Frosted Liquid/Dark Glass Sidebar Card)
    // =========================================================================
    private fun renderScoreboard(
        ctx: GuiGraphicsExtractor,
        style: Preset,
        hudW: Float,
        hudH: Float,
        dt: Float,
    ) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val sb = level.scoreboard
        val team = sb.getPlayersTeam(player.scoreboardName)
        val objective = team?.color?.orElse(null)?.let { sb.getDisplayObjective(it.displaySlot()) }
            ?: sb.getDisplayObjective(DisplaySlot.SIDEBAR)
            ?: return

        val numberFormat: NumberFormat = objective.numberFormatOrDefault(StyledFormat.SIDEBAR_DEFAULT)
        val entries = sb.listPlayerScores(objective)
            .filter { !it.isHidden }
            .sortedWith(MixinHudAccessor.getScoreboardEntryComparator())
            .take(15)

        val fontSize = 16.5f
        val headerSize = 18f
        val rowH = 22f
        val padX = 14f
        val padY = 12f
        val showScores = !ScoreboardGroup.hideRedScores

        val headerComp = objective.displayName
        val headerW = UiDraw.measureComponent(headerComp, headerSize, UiFontWeight.BOLD)
        var maxContentW = max(130f, headerW)

        val formattedRows = ArrayList<Pair<net.minecraft.network.chat.Component, net.minecraft.network.chat.Component?>>(entries.size)
        for (entry: PlayerScoreEntry in entries) {
            val pTeam = sb.getPlayersTeam(entry.owner())
            val nameComp = PlayerTeam.formatNameForTeam(pTeam, entry.ownerName())
            val scoreComp = if (showScores) entry.formatValue(numberFormat) else null
            val nw = UiDraw.measureComponent(nameComp, fontSize, UiFontWeight.MEDIUM)
            val sw = scoreComp?.let { UiDraw.measureComponent(it, fontSize, UiFontWeight.MEDIUM) + 14f } ?: 0f
            maxContentW = max(maxContentW, nw + sw)
            formattedRows.add(nameComp to scoreComp)
        }

        val targetW = maxContentW + padX * 2f
        val targetH = padY * 2f + 26f + formattedRows.size * rowH
        sbAnimW = if (sbAnimW <= 1f) targetW else UiAnimation.expLerp(sbAnimW, targetW, 12f, dt)
        sbAnimH = if (sbAnimH <= 1f) targetH else UiAnimation.expLerp(sbAnimH, targetH, 12f, dt)

        val x = hudW - ScoreboardGroup.offsetX - sbAnimW
        // Place cleanly below ArrayList (or centered vertically if ArrayList is short)
        val minY = max(lastArrayListBottomY + 18f, hudH * 0.5f - sbAnimH * 0.5f)
        val y = (minY + ScoreboardGroup.offsetY).coerceIn(20f, max(20f, hudH - sbAnimH - 120f))
        val radius = 14f

        when (style) {
            Preset.LIQUID_GLASS -> {
                PharosHudSurface.drawLiquidGlassWaveCard(
                    ctx, x, y, sbAnimW, sbAnimH, radius,
                    fillRatio = 1.0f,
                    sloshAmp = 0.14f,
                    wavePhase01 = (timeSec * 0.22f) % 1f,
                    tintRgb = 0x162234,
                    opacity = 0.88f,
                    shadowSpread = 8f,
                )
            }
            Preset.DARK_GLASS -> {
                PharosHudSurface.drawDarkFrostedCard(
                    ctx, x, y, sbAnimW, sbAnimH, radius,
                    opacity = 0.86f,
                    frostStrength = 0.72f,
                    rimStrength = 0.45f,
                    shadowSpread = 9f,
                )
            }
            Preset.CLASSIC -> {
                PharosHudSurface.drawClassicCard(ctx, x, y, sbAnimW, sbAnimH, radius = 6f, opacity = 0.84f)
            }
        }

        // Centered scoreboard header
        UiDraw.drawComponent(
            ctx, headerComp,
            x + (sbAnimW - headerW) * 0.5f,
            y + padY,
            headerSize, 0xFFFFFFFF.toInt(), UiFontWeight.BOLD, shadow = true,
        )

        var ry = y + padY + 26f
        for ((nameComp, scoreComp) in formattedRows) {
            UiDraw.drawComponent(ctx, nameComp, x + padX, ry, fontSize, 0xFFF4F7FC.toInt(), UiFontWeight.MEDIUM, shadow = true)
            if (scoreComp != null) {
                val sw = UiDraw.measureComponent(scoreComp, fontSize, UiFontWeight.MEDIUM)
                UiDraw.drawComponent(ctx, scoreComp, x + sbAnimW - padX - sw, ry, fontSize, 0xFFFF5E5E.toInt(), UiFontWeight.MEDIUM, shadow = true)
            }
            ry += rowH
        }
    }

    // =========================================================================
    // Formatting & Color Utilities
    // =========================================================================
    private fun formatOneDecimal(v: Float): String {
        val tenths = floor((v.coerceAtLeast(0f) * 10f) + 0.5f).toInt()
        return "${tenths / 10}.${tenths % 10}"
    }

    private fun formatDuration(ticks: Int): String {
        val totalSec = (ticks / 20).coerceAtLeast(0)
        val m = totalSec / 60
        val s = totalSec % 60
        return if (s < 10) "$m:0$s" else "$m:$s"
    }

    private fun formatMillis(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return if (s < 10L) "$m:0$s" else "$m:$s"
    }

    private fun toRoman(n: Int): String = when (n) {
        1 -> "I"
        2 -> "II"
        3 -> "III"
        4 -> "IV"
        5 -> "V"
        else -> n.toString()
    }

    private fun brightenForGlow(rgb: Int): Int {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        val hsb = Color.RGBtoHSB(r, g, b, null)
        return Color.HSBtoRGB(hsb[0], max(hsb[1], 0.72f), max(hsb[2], 0.92f)) and 0x00FFFFFF
    }

    private fun lerpRgb(argbA: Int, argbB: Int, t: Float, alpha: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val inv = 1f - k
        val r = (((argbA shr 16) and 0xFF) * inv + ((argbB shr 16) and 0xFF) * k).toInt()
        val g = (((argbA shr 8) and 0xFF) * inv + ((argbB shr 8) and 0xFF) * k).toInt()
        val b = ((argbA and 0xFF) * inv + (argbB and 0xFF) * k).toInt()
        return ARGB.color((alpha * 255f).toInt().coerceIn(0, 255), r, g, b)
    }
}
