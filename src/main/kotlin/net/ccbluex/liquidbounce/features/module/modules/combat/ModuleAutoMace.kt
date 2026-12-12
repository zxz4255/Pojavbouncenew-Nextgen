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
package net.ccbluex.liquidbounce.features.module.modules.combat

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.MaceItem
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.network
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.squaredBoxedDistanceTo
import net.ccbluex.liquidbounce.utils.inventory.ArmorItemSlot
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.InventoryAction
import net.ccbluex.liquidbounce.utils.inventory.InventoryManager
import net.ccbluex.liquidbounce.utils.inventory.PlayerInventoryConstraints
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findClosestSlot
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.ccbluex.liquidbounce.utils.item.isChestArmor
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.network.sendHeldItemChange
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot

/**
 * AutoMace
 *
 * 自动用重锤打人: 空中下落时对准目标, 下落距离够了就开砸, 并可选自动穿鞘翅起飞、
 * 用烟花推进爬升、落地后换回胸甲。
 *
 * 移植自 EHLiquidBounce 26.2 CN 1.2.0 的 AutoMace。原版用 `ScheduleInventoryActionEvent`
 * 排队点击, 这一版换成了 26.3 的 `InventoryAction` 直点 (SWAP) + 交换冷却。
 */
@Suppress("TooManyFunctions")
object ModuleAutoMace : ClientModule(
    "AutoMace",
    ModuleCategories.COMBAT,
    aliases = listOf("AutoMaceSlam", "MaceSlam", "MaceAura"),
    disableOnQuit = true,
) {

    private enum class Mode(override val tag: String) : Tagged {
        LAWFUL("Lawful"),
        VIOLENCE("Violence"),
    }

    // Enabled by default. Disabling this switch preserves the older 157 behaviour & settings.
    private val rocketCycle by boolean("RocketCycle", true).onChanged { resetState() }
    private val cycleRate by float("CycleRate", 0.4f, 0.05f..2f, "/s").visibleWhen { rocketCycle }
    private val climbHeight by float("ClimbHeight", 12f, 6f..40f, "m").visibleWhen { rocketCycle }
    private val climbPitch by float("ClimbPitch", 72f, 25f..89f, "°").visibleWhen { rocketCycle }
    private val releaseHeight by float("ReleaseHeight", 7.5f, 4f..16f, "m").visibleWhen { rocketCycle }
    private val alignment by float("Alignment", 2.2f, 0.4f..4f, "m").visibleWhen { rocketCycle }
    private val leadTicks by float("LeadTicks", 2.5f, 0f..6f, "ticks").visibleWhen { rocketCycle }
    private val turnLimit by float("TurnLimit", 65f, 5f..180f, "°").visibleWhen { rocketCycle }
    private val rocketsPerCycle by int("RocketsPerCycle", 1, 1..5).visibleWhen { rocketCycle }
    private val cycleTimeout by int("CycleTimeout", 140, 40..320, "ticks").visibleWhen { rocketCycle }
    private val retryDelay by int("RetryDelay", 18, 4..100, "ticks").visibleWhen { rocketCycle }
    private val minCharge by float("MinCharge", 0.0f, 0.0f..1.0f).visibleWhen { rocketCycle }

    private val targetRange by float("TargetRange", 48.0f, 8.0f..128.0f)
    private val attackRange by float("AttackRange", 2.8f, 1.0f..4.0f)
    private val minFallDistance by float("MinFallDistance", 1.5f, 0.0f..10.0f)
    private val cooldown by int("Cooldown", 4, 0..40)
    private val rotate by boolean("Rotate", true)
    private val rotations = tree(RotationsValueGroup(this))
    private val swingMode by enumChoice("SwingMode", SwingMode.DO_NOT_HIDE)
    private val mode by enumChoice("Mode", Mode.LAWFUL).visibleWhen { !rocketCycle }
    private val diveFirework by boolean("DiveFirework", true).visibleWhen { !rocketCycle }
    private val multiAttack by boolean("MultiAttack", true).visibleWhen { !rocketCycle }
    private val multiAttackTargets by int("MultiAttackTargets", 3, 1..8).visibleWhen { !rocketCycle }
    private val autoElytra by boolean("AutoElytra", true)
    private val restoreChestplate by boolean("RestoreChestplate", true)
    private val autoFirework by boolean("AutoFirework", true)
    private val fireworkBoost by boolean("FireworkBoost", false).visibleWhen { !rocketCycle }
    private val windBurstChain by boolean("WindBurstChain", true).visibleWhen { !rocketCycle }
    private val fireworkCooldown by int("FireworkCooldown", 12, 2..60)
    private val autoSwitchMace by boolean("AutoSwitchMace", true)
    private val fastSwap by boolean("FastSwap", true)

    @Suppress("unused")
    private val constraints = tree(PlayerInventoryConstraints())

    private val slotsToSearch = Slots.Hotbar
    private val fireworkSlots = Slots.OffhandWithHotbar

    private var attackCooldown = 0
    private var fireworkTicks = 0
    private var swapCooldown = 0
    private var idleTicks = 0
    private var pendingElytra = false
    private var pendingChestplate = false
    private var pendingStrip = false
    private var strikeMode = false
    private var strikeTicks = 0
    private var climbing = false
    private var windBurstBoost = false
    private var lastTarget: LivingEntity? = null
    private var recovery = false
    private var recoveryStartY = 0.0
    private var takeoffCooldown = 0
    private var fireworkFlight = 0
    private var hudTarget: LivingEntity? = null
    private var hudRefresh = 0

    private val isViolence get() = mode == Mode.VIOLENCE
    private val swapDelay get() = if (isViolence) 2 else 5

    override fun onEnabled() {
        if (!checkRequirementsOrDisable()) {
            return
        }
    }

    override fun onDisabled() {
        if (inGame && originalSlot >= 0) returnControls()
        resetState()
    }

    private fun resetState() {
        clearFlight()
        lastTarget = null
        attackCooldown = 0
        fireworkTicks = 0
        swapCooldown = 0
        idleTicks = 0
        pendingElytra = false
        pendingChestplate = false
        pendingStrip = false
        strikeMode = false
        strikeTicks = 0
        climbing = false
        windBurstBoost = false
        recovery = false
        recoveryStartY = 0.0
        takeoffCooldown = 0
        fireworkFlight = 0
        hudTarget = null
        hudRefresh = 0
    }

    // ---------------------------------- 需求检查 ----------------------------------

    private fun hasMaceAvailable() = slotsToSearch.any { it.itemStack.item == Items.MACE }

    private fun hasFireworkAvailable() = fireworkSlots.any { it.itemStack.item == Items.FIREWORK_ROCKET }

    private fun missingRequirement(): String? = when {
        !hasMaceAvailable() -> "重锤"
        autoFirework && !hasFireworkAvailable() -> "烟花"
        rocketCycle && autoElytra && ArmorItemSlot.CHEST.itemStack.item != Items.ELYTRA &&
            slotsToSearch.none { it.itemStack.item == Items.ELYTRA && !it.itemStack.nextDamageWillBreak() } -> "可用鞘翅"
        else -> null
    }

    private fun checkRequirementsOrDisable(): Boolean {
        if (!inGame) {
            return true
        }

        val missing = missingRequirement() ?: return true
        enabled = false
        notification("AutoMace", "缺少$missing，已关闭", NotificationEvent.Severity.ERROR)
        return false
    }

    // ---------------------------------- 装备交换 ----------------------------------

    /**
     * 一次只换一件, 换完进冷却。原来是靠 `ScheduleInventoryActionEvent` 排队点击,
     * 这一版直接发一次 SWAP 点击 (胸甲槽 ↔ 快捷栏格)。
     */
    private fun processInventoryWork() {
        if (swapCooldown > 0) {
            return
        }

        val chestStack = ArmorItemSlot.CHEST.itemStack
        val slot = when {
            pendingElytra && chestStack.item != Items.ELYTRA ->
                slotsToSearch.findSlot { it.item == Items.ELYTRA && !it.nextDamageWillBreak() }

            pendingChestplate && chestStack.item == Items.ELYTRA ->
                slotsToSearch.findSlot { it.isChestArmor }

            pendingStrip && chestStack.item == Items.ELYTRA ->
                Slots.Hotbar.findSlot { it.isEmpty }

            else -> null
        } ?: return

        if (!swapChestWith(slot)) {
            return
        }

        pendingElytra = false
        pendingChestplate = false
        pendingStrip = false
        swapCooldown = if (fastSwap) 1 else swapDelay
    }

    private fun swapChestWith(slot: HotbarItemSlot): Boolean {
        if (InventoryManager.isInventoryOpenServerSide) {
            return false
        }

        return InventoryAction.Click.performSwap(from = ArmorItemSlot.CHEST, to = slot).performAction()
    }

    private fun requestArmorSwap() {
        val hasChestplate = slotsToSearch.any { it.itemStack.isChestArmor }
        pendingChestplate = hasChestplate
        pendingStrip = !hasChestplate
    }

    // ---------------------------------- 鞘翅 / 起飞 ----------------------------------

    private fun prepareElytra(): Boolean {
        if (ArmorItemSlot.CHEST.itemStack.item == Items.ELYTRA) {
            pendingElytra = false
            return true
        }

        val hasElytra = slotsToSearch.any {
            it.itemStack.item == Items.ELYTRA && !it.itemStack.nextDamageWillBreak()
        }

        pendingElytra = hasElytra
        return !hasElytra
    }

    private fun takeOff(force: Boolean = false) {
        if (takeoffCooldown > 0) {
            return
        }

        if (player.onGround()) {
            player.jumpFromGround()
            takeoffCooldown = 4
            return
        }

        if (player.isInWater || player.isInLava) {
            return
        }

        if (!force && player.deltaMovement.y > 0.08) {
            return
        }

        player.startFallFlying()
        network.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
        takeoffCooldown = 6
    }

    private fun autoClimbPitch() = -30.0f
    private fun autoWindBurstPitch() = -15.0f

    // ---------------------------------- 攻击 ----------------------------------

    private fun reachSq(): Double {
        val reach = (attackRange + 0.1).toDouble()
        return reach * reach
    }

    private fun strikeStartDistanceSq(): Double {
        val distance = (attackRange + 1.5f).toDouble()
        return distance * distance
    }

    private fun eyeDistanceSq(target: LivingEntity): Double {
        val center = target.position().add(0.0, target.bbHeight * 0.5, 0.0)
        return player.eyePosition.distanceToSqr(center)
    }

    private fun canAttackNow(target: LivingEntity): Boolean {
        if (player.onGround()) {
            return false
        }

        if (player.isFallFlying || ArmorItemSlot.CHEST.itemStack.item == Items.ELYTRA) {
            return false
        }

        if (player.fallDistance < minFallDistance) {
            return false
        }

        if (target.boundingBox.distanceToSqr(player.eyePosition) > reachSq()) {
            return false
        }

        return player.hasLineOfSight(target)
    }

    private fun performAttack(target: LivingEntity) {
        attackEntity(target, swingMode, true)
        attackCooldown = cooldown

        if (isViolence && multiAttack) {
            attackNearbyTargets(target)
        }

        if (autoElytra) {
            recovery = true
            recoveryStartY = player.y
            climbing = true
            strikeMode = false
            pendingElytra = true
            pendingChestplate = false
            pendingStrip = false
            swapCooldown = 0
            fireworkTicks = 0
            fireworkFlight = 0
            windBurstBoost = false
        }
    }

    private fun attackNearbyTargets(primary: LivingEntity) {
        val max = (multiAttackTargets - 1).coerceAtLeast(0)
        if (max == 0) {
            return
        }

        world.entitiesForRendering()
            .filterIsInstance<LivingEntity>()
            .filter { it !== player && it !== primary && it.isAlive && it.shouldBeAttacked() }
            .filter { eyeDistanceSq(it) <= reachSq() && player.hasLineOfSight(it) }
            .sortedBy { player.distanceToSqr(it) }
            .take(max)
            .forEach { attackEntity(it, swingMode, true) }
    }

    private fun findTarget(combatOnly: Boolean): LivingEntity? {
        val maxDistanceSq = (targetRange * targetRange).toDouble()

        return world.entitiesForRendering()
            .filterIsInstance<LivingEntity>()
            .asSequence()
            .filter { it !== player && it.isAlive && it.shouldBeAttacked() }
            .filter { !combatOnly || it is Enemy || it is Player }
            .filter { player.distanceToSqr(it) <= maxDistanceSq }
            .minByOrNull { player.distanceToSqr(it) }
    }

    private fun findTarget(): LivingEntity? = findTarget(combatOnly = true) ?: findTarget(combatOnly = false)

    private fun ensureMace(): Boolean {
        if (player.mainHandItem.item == Items.MACE) {
            return true
        }

        if (!autoSwitchMace) {
            return false
        }

        val slot = Slots.Hotbar.findClosestSlot(Items.MACE) ?: return false
        val index = slot.inventorySlot
        if (player.inventory.selectedSlot != index) {
            player.inventory.selectedSlot = index
            network.sendHeldItemChange(index)
        }

        return player.mainHandItem.item == Items.MACE
    }

    // ---------------------------------- 瞄准 ----------------------------------

    private fun rotationTo(target: LivingEntity): Rotation {
        val aimPoint = target.position().add(0.0, target.bbHeight * 0.5, 0.0)
        return Rotation.lookingAt(aimPoint, player.eyePosition)
    }

    private fun aimAt(target: LivingEntity) = aim(rotationTo(target))

    private fun aim(rotation: Rotation) {
        RotationManager.setRotationTarget(
            rotation,
            considerInventory = false,
            valueGroup = rotations,
            Priority.IMPORTANT_FOR_USAGE_2,
            this,
        )
    }

    // ---------------------------------- 目标 HUD ----------------------------------

    private fun updateTargetHud(target: LivingEntity?) {
        if (hudRefresh > 0) {
            hudRefresh--
        }

        if (target === hudTarget && hudRefresh > 0) {
            return
        }

        hudTarget = target
        hudRefresh = 5
    }

    // ---------------------------------- 俯冲攻击 ----------------------------------

    private fun startStrike() {
        strikeMode = true
        strikeTicks = 0
        pendingElytra = false
        requestArmorSwap()
    }

    private fun handleStrike(target: LivingEntity) {
        strikeTicks++
        if (strikeTicks > 18) {
            strikeMode = false
            pendingElytra = true
            swapCooldown = 0
            return
        }

        if (ArmorItemSlot.CHEST.itemStack.item == Items.ELYTRA) {
            if (swapCooldown == 0) {
                requestArmorSwap()
            }

            if (rotate) {
                aimAt(target)
            }

            return
        }

        pendingChestplate = false
        pendingStrip = false

        if (!ensureMace()) {
            return
        }

        if (rotate) {
            aimAt(target)
        }

        if (player.onGround() && !canAttackNow(target)) {
            strikeMode = false
            if (autoElytra) {
                pendingElytra = true
            }

            return
        }

        if (attackCooldown == 0 && canAttackNow(target)) {
            performAttack(target)
            strikeMode = false
            if (autoElytra) {
                pendingElytra = true
            }
        }
    }

    // ---------------------------------- 复活 / 爬升 ----------------------------------

    private fun handleRecovery(target: LivingEntity?): Boolean {
        if (!autoElytra) {
            recovery = false
            windBurstBoost = false
            return false
        }

        if (!prepareElytra()) {
            return true
        }

        if (!player.isFallFlying) {
            takeOff(force = true)
            return true
        }

        val baseY = target?.y ?: recoveryStartY
        if (player.y >= baseY + 3.0) {
            recovery = false
            windBurstBoost = false
            climbing = false
            return false
        }

        val yaw = target?.let {
            Rotation.lookingAt(it.position().add(0.0, it.bbHeight * 0.5, 0.0), player.eyePosition).yRot
        } ?: player.yRot

        val climbRotation = Rotation(yaw, autoClimbPitch())
        if (rotate && target != null) {
            aim(climbRotation)
        }

        if (autoFirework && fireworkTicks == 0) {
            fireworkSlots.findSlot(Items.FIREWORK_ROCKET)?.let { firework ->
                useFirework(firework, climbRotation)
                fireworkTicks = fireworkCooldown
            }
        }

        return true
    }

    private fun useFirework(slot: HotbarItemSlot, rotation: Rotation) {
        useHotbarSlotOrOffhand(slot, 1, rotation.yRot, rotation.xRot)
    }

    // ---------------------------------- 每 tick ----------------------------------

    @Suppress("unused", "LongMethod", "CognitiveComplexMethod")
    private val tickHandler = handler<GameTickEvent> {
        if (!inGame) {
            return@handler
        }

        if (attackCooldown > 0) attackCooldown--
        if (fireworkTicks > 0) fireworkTicks--
        if (swapCooldown > 0) swapCooldown--
        if (takeoffCooldown > 0) takeoffCooldown--
        if (fireworkFlight > 0) fireworkFlight--

        if (rocketCycle) {
            rocketTick()
            return@handler
        }
        processInventoryWork()

        val target = findTarget()
        updateTargetHud(target)

        if (recovery && handleRecovery(target)) {
            return@handler
        }

        if (target == null) {
            idleTicks++
            lastTarget = null
            strikeMode = false

            if (autoElytra && !player.onGround() && prepareElytra()) {
                if (!player.isFallFlying) {
                    takeOff()
                }

                return@handler
            }

            climbing = false
            pendingElytra = false
            pendingStrip = false

            if (idleTicks > 100 && restoreChestplate && ArmorItemSlot.CHEST.itemStack.item == Items.ELYTRA) {
                pendingChestplate = true
            }

            return@handler
        }

        idleTicks = 0

        if (target !== lastTarget) {
            lastTarget = target
            climbing = false
            strikeMode = false
        }

        if (strikeMode) {
            handleStrike(target)
            return@handler
        }

        if (autoElytra && !prepareElytra()) {
            return@handler
        }

        if (autoElytra && !player.isFallFlying) {
            takeOff()
            return@handler
        }

        if (!ensureMace()) {
            return@handler
        }

        handleTargetMovement(target)
    }

    private val elytraActive: Boolean
        get() = autoElytra && player.isFallFlying

    /** 已经在目标上方且横向还有距离: 补一发烟花飞过去。 */
    private fun shouldBoostFirework(horizontalDistance: Double, atClimbCeiling: Boolean): Boolean {
        if (!fireworkBoost || !elytraActive || climbing || !atClimbCeiling || fireworkFlight != 0) {
            return false
        }

        return horizontalDistance > attackRange + 1.0
    }

    /** 从目标上方俯冲时补一发烟花提速。 */
    private fun shouldDiveFirework(target: LivingEntity, horizontalDistance: Double): Boolean {
        if (!isViolence || !diveFirework || !autoFirework || !elytraActive || climbing) {
            return false
        }

        if (player.y <= target.y + 2.0 || fireworkTicks != 0) {
            return false
        }

        if (horizontalDistance <= attackRange + 1.0 || horizontalDistance > 24.0) {
            return false
        }

        return player.deltaMovement.y < -0.05
    }

    /** 高度和距离都到位了, 开始俯冲砸。 */
    private fun shouldStartStrike(target: LivingEntity, horizontalDistance: Double): Boolean {
        if (!elytraActive || player.y <= target.y + 1.0) {
            return false
        }

        if (horizontalDistance > attackRange + 1.5) {
            return false
        }

        return target.squaredBoxedDistanceTo(player) <= strikeStartDistanceSq()
    }

    /** 高空横向追击补烟花。 */
    private fun handleFireworkBoost(rotation: Rotation, horizontalDistance: Double, atClimbCeiling: Boolean): Boolean {
        if (!shouldBoostFirework(horizontalDistance, atClimbCeiling)) {
            return false
        }

        val boostRotation = Rotation(rotation.yRot, autoClimbPitch())
        if (rotate) {
            aim(boostRotation)
        }

        val firework = fireworkSlots.findSlot(Items.FIREWORK_ROCKET) ?: return false
        useFirework(firework, boostRotation)
        fireworkFlight = 32
        fireworkTicks = 3
        return true
    }

    /** 风爆连锁起手: 抬高或者转爬升。 */
    private fun handleWindBurst(target: LivingEntity, rotation: Rotation): Boolean {
        if (!elytraActive || !windBurstBoost || !windBurstChain) {
            return false
        }

        if (isViolence && player.y <= target.y + 2.0) {
            windBurstBoost = false
            climbing = true
            return false
        }

        val boostRotation = Rotation(rotation.yRot, autoWindBurstPitch())
        if (rotate) {
            aim(boostRotation)
        }

        if (fireworkTicks == 0 && autoFirework) {
            fireworkSlots.findSlot(Items.FIREWORK_ROCKET)?.let { firework ->
                useFirework(firework, boostRotation)
                fireworkTicks = fireworkCooldown
            }
        }

        windBurstBoost = false
        return true
    }

    /** 俯冲追击补烟花。 */
    private fun handleDiveFirework(target: LivingEntity, rotation: Rotation, horizontalDistance: Double): Boolean {
        if (!shouldDiveFirework(target, horizontalDistance)) {
            return false
        }

        val diveRotation = Rotation(rotation.yRot, autoClimbPitch())
        if (rotate) {
            aim(diveRotation)
        }

        val firework = fireworkSlots.findSlot(Items.FIREWORK_ROCKET) ?: return false
        useFirework(firework, diveRotation)
        fireworkTicks = fireworkCooldown.coerceAtMost(8)
        return true
    }

    private fun handleTargetMovement(target: LivingEntity) {
        val targetCenterY = target.y + target.bbHeight * 0.5
        val horizontalDistance = hypot(target.x - player.x, target.z - player.z)
        val playerCenterY = player.y + player.bbHeight * 0.5
        val rotation = rotationTo(target)

        if (handleFireworkBoost(rotation, horizontalDistance, playerCenterY >= targetCenterY + 3.0)) {
            return
        }

        if (handleWindBurst(target, rotation)) {
            return
        }

        if (elytraActive && handleClimbing(playerCenterY, targetCenterY, rotation.yRot)) {
            return
        }

        if (rotate) {
            aim(rotation)
        }

        if (handleDiveFirework(target, rotation, horizontalDistance)) {
            return
        }

        if (shouldStartStrike(target, horizontalDistance)) {
            startStrike()
        } else if (!elytraActive && canAttackNow(target) && attackCooldown == 0) {
            performAttack(target)
        }
    }

    /**
     * 鞘翅滑翔时的爬升: 目标比玩家高就抬头, 到足够高度就停止, 期间按需补烟花。
     *
     * @return true 表示这一 tick 的动作用完了
     */
    private fun handleClimbing(playerCenterY: Double, targetCenterY: Double, yaw: Float): Boolean {
        if (!climbing && playerCenterY < targetCenterY + 5.0) {
            climbing = true
        }

        if (!climbing || !autoFirework) {
            return false
        }

        if (playerCenterY >= targetCenterY + 3.0) {
            climbing = false
            return false
        }

        val climbRotation = Rotation(yaw, autoClimbPitch())
        if (rotate) {
            aim(climbRotation)
        }

        if (fireworkTicks == 0) {
            fireworkSlots.findSlot(Items.FIREWORK_ROCKET)?.let { firework ->
                useFirework(firework, climbRotation)
                fireworkTicks = fireworkCooldown
            }
        }

        return true
    }

    // This path uses the normal movement input, visible hotbar, vanilla item use and attack.
    // Never substitute a second target during a descent or issue multiple hits per drop.
    private enum class Flight { READY, LAUNCH, CLIMB, APPROACH, DROP, RECOVER }
    private var flight = Flight.READY
    private var locked: Player? = null
    private var phaseTicks = 0
    private var cycleTicks = 0
    private var restartIn = 0
    private var pulseJump = false
    private var boosts = 0
    private var originalSlot = -1
    private var armorSlot: HotbarItemSlot? = null
    private var missTicks = 0

    private fun phase(next: Flight) {
        flight = next
        phaseTicks = 0
        pulseJump = false
    }

    private fun clearFlight() {
        phase(Flight.READY)
        locked = null
        cycleTicks = 0
        restartIn = 0
        originalSlot = -1
        armorSlot = null
        boosts = 0
        missTicks = 0
    }

    @Suppress("unused")
    private val worldReset = handler<WorldChangeEvent> { resetState() }

    @Suppress("unused")
    private val jumpInput = handler<MovementInputEvent> { event ->
        if (rocketCycle && flight == Flight.LAUNCH && inGame && mc.gui.screen() == null &&
            !player.isFallFlying && locked != null) {
            // An actual rising edge (jump, release, jump) lets LocalPlayer tryToStartFallFlying.
            event.jump = pulseJump
        }
    }

    private fun eligible(p: Player): Boolean = p !== player && p.isAlive && !p.isRemoved &&
        !p.isSpectator && !p.isCreative && p.level() === world && p.shouldBeAttacked() &&
        player.distanceToSqr(p) <= targetRange.toDouble() * targetRange

    private fun selectPlayer(): Player? {
        var best: Player? = null
        var distance = Double.POSITIVE_INFINITY
        for (other in world.players()) {
            val d = player.distanceToSqr(other)
            if (d < distance && eligible(other) && player.hasLineOfSight(other)) {
                best = other
                distance = d
            }
        }
        return best
    }

    private fun releaseSlot(): HotbarItemSlot? {
        val old = armorSlot
        if (old != null && (old.itemStack.isChestArmor || old.itemStack.isEmpty)) return old
        return slotsToSearch.findSlot { it.isChestArmor && it.item != Items.ELYTRA }
            ?: slotsToSearch.findSlot { it.isEmpty }
    }

    private fun equipFlightGear(): Boolean {
        val current = ArmorItemSlot.CHEST.itemStack
        if (current.item == Items.ELYTRA) return !current.nextDamageWillBreak()
        if (!autoElytra || swapCooldown > 0 || !(current.isEmpty || current.isChestArmor)) return false
        val slot = slotsToSearch.findSlot { it.item == Items.ELYTRA && !it.nextDamageWillBreak() } ?: return false
        if (swapChestWith(slot)) {
            armorSlot = slot
            swapCooldown = if (fastSwap) 1 else 4
        }
        return false // wait for the equipped stack, not the return value of the click
    }

    private fun unequipWings(): Boolean {
        if (ArmorItemSlot.CHEST.itemStack.item != Items.ELYTRA) return !player.isFallFlying
        if (swapCooldown != 0) return false
        val slot = releaseSlot() ?: return false
        if (swapChestWith(slot)) swapCooldown = if (fastSwap) 1 else 4
        return false
    }

    private fun returnControls() {
        if (originalSlot in 0..8) player.inventory.selectedSlot = originalSlot
        originalSlot = -1
        // Do not remove wings in mid-air on a cancellation. Only return a known original plate.
        val slot = armorSlot
        if (player.onGround() && restoreChestplate && slot != null && slot.itemStack.isChestArmor &&
            mc.gui.screen() == null && ArmorItemSlot.CHEST.itemStack.item == Items.ELYTRA) {
            swapChestWith(slot)
        }
        armorSlot = null
    }

    private fun endCycle(missed: Boolean) {
        locked = null
        missTicks = 0
        if (missed) restartIn = maxOf(restartIn, retryDelay)
        phase(Flight.RECOVER)
    }

    private fun guide(rotation: Rotation) {
        if (!rotate) return
        player.yRot += Mth.wrapDegrees(rotation.yRot - player.yRot).coerceIn(-turnLimit, turnLimit)
        player.xRot += (rotation.xRot - player.xRot).coerceIn(-turnLimit, turnLimit)
        player.xRot = player.xRot.coerceIn(-90f, 90f)
    }

    private fun useBoost() {
        if (!autoFirework || boosts >= rocketsPerCycle || fireworkTicks > 0 || !player.isFallFlying) return
        val slot = fireworkSlots.findSlot(Items.FIREWORK_ROCKET) ?: return
        val game = mc.gameMode ?: return
        val before = player.inventory.selectedSlot
        slot.hotbarIndex?.let { player.inventory.selectedSlot = it }
        try {
            if (game.useItem(player, slot.useHand).consumesAction()) {
                boosts++
                fireworkTicks = fireworkCooldown
            } else fireworkTicks = 4
        } finally {
            player.inventory.selectedSlot = before
        }
    }

    private fun rocketTick() {
        pulseJump = false
        if (restartIn > 0) --restartIn
        if (!player.isAlive || player.isSpectator || player.isPassenger || player.isInWater || player.isInLava ||
            player.abilities.flying || mc.gui.screen() != null || mc.gui.overlay() != null || player.isUsingItem) {
            if (flight != Flight.READY && flight != Flight.RECOVER) endCycle(true)
            return
        }
        if (flight == Flight.RECOVER) {
            if (phaseTicks++ == 0) returnControls()
            if (restartIn == 0 && attackCooldown == 0) phase(Flight.READY)
            return
        }
        if (flight == Flight.READY) {
            if (restartIn > 0 || attackCooldown > 0) return
            val candidate = selectPlayer() ?: return
            if (!checkRequirementsOrDisable()) return
            if (!autoSwitchMace && player.mainHandItem.item != Items.MACE) return
            if (!autoElytra && !player.isFallFlying && player.onGround()) return
            locked = candidate
            cycleTicks = 0
            boosts = 0
            originalSlot = player.inventory.selectedSlot
            restartIn = kotlin.math.ceil(20.0 / cycleRate).toInt()
            phase(if (!autoElytra && !player.isFallFlying) Flight.DROP else Flight.LAUNCH)
        }
        val p = locked
        if (p == null || !eligible(p) || ++cycleTicks > cycleTimeout || !hasMaceAvailable()) {
            endCycle(true)
            return
        }
        phaseTicks++
        if (!player.hasLineOfSight(p)) {
            if (++missTicks > 5) endCycle(true)
            return
        }
        missTicks = 0
        val delta = p.position().subtract(player.position())
        val height = -delta.y
        val horizontal = delta.horizontalDistance()
        val look = Rotation.lookingAt(p.position().add(0.0, p.bbHeight * 0.58, 0.0), player.eyePosition)
        val up = Rotation(look.yRot, -climbPitch)
        when (flight) {
            Flight.LAUNCH -> {
                if (phaseTicks > 36) return endCycle(true)
                if (!equipFlightGear()) return
                // Without a swap destination the client could never leave gliding for a smash.
                if (releaseSlot() == null) return endCycle(true)
                guide(up)
                if (player.isFallFlying) {
                    phase(Flight.CLIMB)
                } else {
                    pulseJump = player.onGround() || phaseTicks % 4 == 0
                }
            }
            Flight.CLIMB -> {
                if (!player.isFallFlying) return endCycle(true)
                if (height >= maxOf(climbHeight, minFallDistance + 3f) ||
                    (height >= minFallDistance + 4.0 && player.deltaMovement.y < -0.1 && boosts != 0)) {
                    phase(Flight.APPROACH)
                    return
                }
                guide(up)
                if (player.xRot <= -climbPitch * 0.8f && (boosts == 0 || player.deltaMovement.y < 0.35)) {
                    useBoost()
                }
                if (autoFirework && boosts == 0 && !hasFireworkAvailable()) endCycle(true)
            }
            Flight.APPROACH -> {
                if (!player.isFallFlying || height < 2.0) return endCycle(true)
                val lead = p.position().add(p.deltaMovement.scale(leadTicks.toDouble()))
                val toLead = lead.subtract(player.position())
                val predicted = toLead.subtract(player.deltaMovement.horizontal().scale(leadTicks.toDouble()))
                val aim = Rotation.lookingAt(player.position().add(predicted.x, 0.0, predicted.z), player.position())
                val pitch = Math.toDegrees(kotlin.math.atan2(height - 1.0, maxOf(0.3, horizontal))).toFloat()
                guide(Rotation(aim.yRot, pitch.coerceIn(6f, 89f)))
                val separation = predicted.horizontalDistance()
                if (height <= maxOf(releaseHeight, minFallDistance + 3f) && player.deltaMovement.y < 0.0 &&
                    (separation <= alignment || horizontal <= alignment * 0.7)) {
                    phase(Flight.DROP)
                    unequipWings()
                }
            }
            Flight.DROP -> {
                if (player.onGround() || phaseTicks > 40) return endCycle(true)
                guide(look)
                if (!unequipWings()) return
                if (player.mainHandItem.item != Items.MACE && autoSwitchMace) {
                    val slot = slotsToSearch.findSlot(Items.MACE) ?: return endCycle(true)
                    player.inventory.selectedSlot = slot.inventorySlot
                }
                if (player.mainHandItem.item != Items.MACE || player.deltaMovement.y >= 0.0 ||
                    !MaceItem.canSmashAttack(player) || player.fallDistance < minFallDistance ||
                    player.getAttackStrengthScale(0.5f) < minCharge || attackCooldown > 0 ||
                    p.boundingBox.distanceToSqr(player.eyePosition) > attackRange * attackRange ||
                    !player.isWithinAttackRange(player.mainHandItem, p.boundingBox, 0.0)) return
                val game = mc.gameMode ?: return
                game.attack(player, p)
                swingMode.swing(InteractionHand.MAIN_HAND)
                attackCooldown = cooldown
                endCycle(false)
            }
            else -> Unit
        }
    }
}
