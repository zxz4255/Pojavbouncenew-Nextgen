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
package net.ccbluex.liquidbounce.features.module.modules.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.EntityHealthUpdateEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.ARGB
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LeavesBlock
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spider Lily (彼岸花)
 *
 * Blankets exposed solid ground blocks around the player with a living 3D meadow of procedural
 * spider lilies (*Lycoris radiata*) featuring recurved 6-petal corollas, upturned sweeping stamens,
 * traveling breeze ripples, footstep parting, and dynamic combat blood-dyeing (white flowers bloom
 * crimson around hit and kill sites).
 */
@Suppress("MagicNumber", "LongMethod", "LongParameterList", "TooManyFunctions")
object ModuleSpiderLily : ClientModule("SpiderLily", ModuleCategories.RENDER) {

    enum class ColorMode(override val tag: String) : Tagged {
        BLOOD_DYE("BloodDye"),
        PURE_WHITE("PureWhite"),
        PURE_RED("PureRed"),
        MIXED("Mixed"),
    }

    private val colorMode by enumChoice("ColorMode", ColorMode.BLOOD_DYE)
    private val range by int("Range", 16, 6..28, "blocks")
    private val verticalRange by int("VerticalRange", 6, 3..12, "blocks")
    private val density by int("Density", 3, 1..4)
    private val scale by float("Scale", 1.0f, 0.6f..1.6f, "x")
    private val windSpeed by float("WindSpeed", 1.35f, 0.0f..3.5f)
    private val windStrength by float("WindStrength", 1.0f, 0.0f..2.5f)
    private val footParting by boolean("FootParting", true)
    private val hitDyeRadius by float("HitDyeRadius", 4.6f, 1.5f..10.0f, "m")
    private val killDyeRadius by float("KillDyeRadius", 8.8f, 3.0f..16.0f, "m")
    private val dyeDuration by float("DyeDuration", 20.0f, 4.0f..60.0f, "s")
    private val fadeBack by boolean("FadeBack", true)
    private val floatingPetals by boolean("FloatingPetals", true)
    private val allowLeaves by boolean("GrowOnLeaves", false)
    private val whiteColor by color("WhiteColor", Color4b(248, 250, 255, 255))
    private val crimsonColor by color("CrimsonColor", Color4b(236, 22, 46, 255))
    private val stemColor by color("StemColor", Color4b(54, 140, 62, 255))

    private const val MAX_BLOOD_ZONES = 28
    private const val MAX_FLOATING_PETALS = 96
    private const val TWO_PI = (PI * 2.0).toFloat()

    // Precomputed unit directions for 6 petals (every 60 deg) and 6 stamens (offset 30 deg)
    private val PETAL_COS = FloatArray(6) { i -> cos(i * (PI / 3.0)).toFloat() }
    private val PETAL_SIN = FloatArray(6) { i -> sin(i * (PI / 3.0)).toFloat() }
    private val STAMEN_COS = FloatArray(6) { i -> cos(i * (PI / 3.0) + PI / 6.0).toFloat() }
    private val STAMEN_SIN = FloatArray(6) { i -> sin(i * (PI / 3.0) + PI / 6.0).toFloat() }

    private class Stalk(
        val ox: Float,
        val oz: Float,
        val height: Float,
        val radius: Float,
        val yawCos: Float,
        val yawSin: Float,
        val leanX: Float,
        val leanZ: Float,
        val phase: Float,
        val dyeThreshold: Float,
        val mixRed: Boolean,
    )

    private class BlockCluster(
        val bx: Int,
        val by: Int,
        val bz: Int,
        val topY: Float,
        val lightFactor: Float,
        val stalks: Array<Stalk>,
    )

    private class BloodZone(
        val x: Double,
        val y: Double,
        val z: Double,
        val maxRadius: Float,
        val spreadSpeed: Float,
        val createdSec: Double,
        val intensity: Float,
    )

    private class DriftingPetal(
        var x: Double,
        var y: Double,
        var z: Double,
        var vx: Double,
        var vy: Double,
        var vz: Double,
        var rot: Float,
        var rotSpeed: Float,
        var size: Float,
        var ageSec: Float,
        var maxAgeSec: Float,
        var crimson: Float,
    )

    private val blockClusters = Long2ObjectOpenHashMap<BlockCluster>(2048)
    private val bloodZones = ArrayList<BloodZone>(MAX_BLOOD_ZONES)
    private val driftingPetals = ArrayList<DriftingPetal>(MAX_FLOATING_PETALS)
    private val trackedHealth = Int2FloatOpenHashMap(64)

    private var lastScanCenterX = Int.MIN_VALUE
    private var lastScanCenterY = Int.MIN_VALUE
    private var lastScanCenterZ = Int.MIN_VALUE
    private var lastScanRange = -1
    private var lastScanVRange = -1
    private var lastScanDensity = -1
    private var lastScanAllowLeaves = false
    private var ticksSinceRefresh = 0
    private var lastFrameNanos = 0L
    private var simTimeSec = 0.0

    override fun onEnabled() {
        resetCache()
        lastFrameNanos = System.nanoTime()
    }

    override fun onDisabled() {
        resetCache()
        bloodZones.clear()
        driftingPetals.clear()
        trackedHealth.clear()
    }

    private fun resetCache() {
        blockClusters.clear()
        lastScanCenterX = Int.MIN_VALUE
        lastScanCenterY = Int.MIN_VALUE
        lastScanCenterZ = Int.MIN_VALUE
        ticksSinceRefresh = 0
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetCache()
        bloodZones.clear()
        driftingPetals.clear()
        trackedHealth.clear()
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (!running) return@handler
        val target = event.entity
        if (target is LivingEntity && target != mc.player) {
            spawnBloodZone(target.x, target.y, target.z, isKill = false)
        }
    }

    @Suppress("unused")
    private val healthUpdateHandler = handler<EntityHealthUpdateEvent> { event ->
        if (!running) return@handler
        val ent = event.entity
        if (ent == mc.player) return@handler
        if (event.new < event.old - 0.1f) {
            val killed = event.new <= 0.01f
            spawnBloodZone(ent.x, ent.y, ent.z, isKill = killed)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val level = mc.level ?: return@handler
        val player = mc.player ?: return@handler

        // Track nearby combat damage & deaths even when attacks originate from projectiles/other players
        val px = player.x
        val py = player.y
        val pz = player.z
        val checkDistSq = (range + 8).toDouble().let { it * it }

        for (entity in level.entitiesForRendering()) {
            if (entity !is LivingEntity || entity == player) continue
            val dx = entity.x - px
            val dz = entity.z - pz
            if (dx * dx + dz * dz > checkDistSq) continue

            val id = entity.id
            val hp = entity.health
            val prev = if (trackedHealth.containsKey(id)) trackedHealth.get(id) else hp
            if (hp <= 0.0f && prev > 0.0f) {
                spawnBloodZone(entity.x, entity.y, entity.z, isKill = true)
            } else if ((hp < prev - 0.15f) || (entity.hurtTime == entity.hurtDuration && entity.hurtDuration > 0)) {
                spawnBloodZone(entity.x, entity.y, entity.z, isKill = false)
            }
            trackedHealth.put(id, hp)
        }
        if (trackedHealth.size > 256) {
            trackedHealth.clear()
        }

        // Refresh ground block clusters cleanly when player moves or every 8 ticks
        val cx = Mth.floor(px)
        val cy = Mth.floor(py)
        val cz = Mth.floor(pz)
        ticksSinceRefresh++

        val moved = absInt(cx - lastScanCenterX) >= 2 ||
            absInt(cy - lastScanCenterY) >= 2 ||
            absInt(cz - lastScanCenterZ) >= 2
        val settingsChanged = range != lastScanRange ||
            verticalRange != lastScanVRange ||
            density != lastScanDensity ||
            allowLeaves != lastScanAllowLeaves

        if (moved || settingsChanged || ticksSinceRefresh >= 10) {
            ticksSinceRefresh = 0
            refreshSurfaceCache(cx, cy, cz, settingsChanged)
        }

        // Spawn gentle ambient floating petals above the meadow
        if (floatingPetals && driftingPetals.size < MAX_FLOATING_PETALS && blockClusters.isNotEmpty()) {
            val spawns = if (bloodZones.isNotEmpty()) 2 else 1
            repeat(spawns) {
                if (driftingPetals.size < MAX_FLOATING_PETALS && Math.random() < 0.42) {
                    val angle = Math.random() * TWO_PI
                    val dist = 1.5 + Math.random() * min(12.0, range * 0.75)
                    val sx = px + cos(angle) * dist
                    val sz = pz + sin(angle) * dist
                    val sy = py + 0.35 + Math.random() * 1.6
                    val dye = computeBloodInfluence(sx, py, sz, 0.5f)
                    val crimson = when (colorMode) {
                        ColorMode.PURE_RED -> 1f
                        ColorMode.PURE_WHITE -> 0f
                        ColorMode.MIXED -> if (Math.random() < 0.5) 1f else 0f
                        ColorMode.BLOOD_DYE -> dye
                    }
                    driftingPetals.add(
                        DriftingPetal(
                            x = sx,
                            y = sy,
                            z = sz,
                            vx = (0.28 + Math.random() * 0.32) * max(0.3f, windStrength),
                            vy = 0.14 + Math.random() * 0.24,
                            vz = (Math.random() - 0.5) * 0.25,
                            rot = (Math.random() * TWO_PI).toFloat(),
                            rotSpeed = ((Math.random() - 0.5) * 3.8).toFloat(),
                            size = (0.045 + Math.random() * 0.035).toFloat() * scale,
                            ageSec = 0f,
                            maxAgeSec = (2.8 + Math.random() * 2.6).toFloat(),
                            crimson = crimson,
                        )
                    )
                }
            }
        }
    }

    private fun spawnBloodZone(x: Double, y: Double, z: Double, isKill: Boolean) {
        val now = simTimeSec
        val targetRadius = if (isKill) killDyeRadius else hitDyeRadius
        val speed = if (isKill) 11.5f else 9.0f

        // Coalesce rapid repeated hits in the same spot so zone cap stays rich across the battlefield
        for (i in bloodZones.indices) {
            val z0 = bloodZones[i]
            val dx = z0.x - x
            val dy = z0.y - y
            val dz = z0.z - z
            if (dx * dx + dy * dy + dz * dz < 1.35 && !isKill && z0.maxRadius <= targetRadius + 0.2f) {
                bloodZones[i] = BloodZone(x, y, z, max(z0.maxRadius, targetRadius), speed, now, 1.0f)
                emitCombatPetalBurst(x, y, z, count = 4)
                return
            }
        }

        if (bloodZones.size >= MAX_BLOOD_ZONES) {
            bloodZones.removeAt(0)
        }
        bloodZones.add(
            BloodZone(
                x = x,
                y = y,
                z = z,
                maxRadius = targetRadius,
                spreadSpeed = speed,
                createdSec = now,
                intensity = if (isKill) 1.25f else 1.0f,
            )
        )
        emitCombatPetalBurst(x, y, z, count = if (isKill) 18 else 6)
    }

    private fun emitCombatPetalBurst(x: Double, y: Double, z: Double, count: Int) {
        if (!floatingPetals) return
        repeat(count) {
            if (driftingPetals.size >= MAX_FLOATING_PETALS) {
                driftingPetals.removeAt(0)
            }
            val a = Math.random() * TWO_PI
            val sp = 0.4 + Math.random() * 1.4
            driftingPetals.add(
                DriftingPetal(
                    x = x + (Math.random() - 0.5) * 0.9,
                    y = y + 0.18 + Math.random() * 0.65,
                    z = z + (Math.random() - 0.5) * 0.9,
                    vx = cos(a) * sp * 0.55,
                    vy = 0.45 + Math.random() * 0.85,
                    vz = sin(a) * sp * 0.55,
                    rot = (Math.random() * TWO_PI).toFloat(),
                    rotSpeed = ((Math.random() - 0.5) * 6.5).toFloat(),
                    size = (0.055 + Math.random() * 0.045).toFloat() * scale,
                    ageSec = 0f,
                    maxAgeSec = (2.0 + Math.random() * 2.2).toFloat(),
                    crimson = if (colorMode == ColorMode.PURE_WHITE) 0f else 1f,
                )
            )
        }
    }

    private fun refreshSurfaceCache(cx: Int, cy: Int, cz: Int, clearAll: Boolean) {
        val level = mc.level ?: return
        if (clearAll) {
            blockClusters.clear()
        }

        val r = range
        val rSq = r * r
        val vr = verticalRange
        val minY = max(level.minY, cy - vr)
        val maxY = min(level.maxY - 1, cy + vr)

        // Evict out-of-range clusters
        val iter = blockClusters.long2ObjectEntrySet().fastIterator()
        while (iter.hasNext()) {
            val c = iter.next().value
            val dx = c.bx - cx
            val dy = c.by - cy
            val dz = c.bz - cz
            if (dx * dx + dz * dz > (r + 2) * (r + 2) || absInt(dy) > vr + 2) {
                iter.remove()
            }
        }

        val pos = BlockPos.MutableBlockPos()
        val abovePos = BlockPos.MutableBlockPos()
        val stalksPerBlock = density

        for (dx in -r..r) {
            val x = cx + dx
            val dxSq = dx * dx
            for (dz in -r..r) {
                if (dxSq + dz * dz > rSq) continue
                val z = cz + dz
                for (y in minY..maxY) {
                    pos.set(x, y, z)
                    val key = pos.asLong()
                    val state = level.getBlockState(pos)
                    if (!isEligibleGround(level, pos, state)) {
                        blockClusters.remove(key)
                        continue
                    }

                    abovePos.set(x, y + 1, z)
                    val aboveState = level.getBlockState(abovePos)
                    if (!isOpenAirAbove(aboveState)) {
                        blockClusters.remove(key)
                        continue
                    }

                    if (blockClusters.containsKey(key)) continue

                    val topOffset = resolveTopOffset(level, pos, state)
                    if (topOffset <= 0.05f) continue

                    val blockLight = level.getBrightness(LightLayer.BLOCK, abovePos)
                    val skyLight = level.getBrightness(LightLayer.SKY, abovePos)
                    val combined = max(blockLight, skyLight).coerceIn(4, 15)
                    val lightFactor = 0.58f + (combined / 15f) * 0.42f

                    blockClusters.put(
                        key,
                        BlockCluster(
                            bx = x,
                            by = y,
                            bz = z,
                            topY = y.toFloat() + topOffset,
                            lightFactor = lightFactor,
                            stalks = generateStalksForBlock(x, y, z, stalksPerBlock),
                        )
                    )
                }
            }
        }

        lastScanCenterX = cx
        lastScanCenterY = cy
        lastScanCenterZ = cz
        lastScanRange = r
        lastScanVRange = vr
        lastScanDensity = stalksPerBlock
        lastScanAllowLeaves = allowLeaves
    }

    private fun isEligibleGround(
        level: net.minecraft.world.level.Level,
        pos: BlockPos,
        state: BlockState,
    ): Boolean {
        if (state.isAir || !state.fluidState.isEmpty) return false
        val block = state.block
        if (!allowLeaves && block is LeavesBlock) return false
        if (block == Blocks.BARRIER || block == Blocks.LIGHT || block == Blocks.STRUCTURE_VOID) return false
        return state.isFaceSturdy(level, pos, Direction.UP)
    }

    private fun isOpenAirAbove(aboveState: BlockState): Boolean {
        if (!aboveState.fluidState.isEmpty) return false
        return aboveState.isAir || aboveState.canBeReplaced()
    }

    private fun resolveTopOffset(
        level: net.minecraft.world.level.Level,
        pos: BlockPos,
        state: BlockState,
    ): Float {
        val shape = state.getCollisionShape(level, pos)
        if (shape.isEmpty) return 1.0f
        return shape.max(Direction.Axis.Y).toFloat().coerceIn(0.0f, 1.0f)
    }

    private fun generateStalksForBlock(bx: Int, by: Int, bz: Int, count: Int): Array<Stalk> {
        var seed = mixHash(bx.toLong() * 73856093L xor by.toLong() * 19349663L xor bz.toLong() * 83492791L)
        return Array(count) { idx ->
            seed = mixHash(seed + idx * 0x9E3779B97F4A7C15UL.toLong())
            val r0 = hashFloat(seed)
            seed = mixHash(seed + 17L)
            val r1 = hashFloat(seed)
            seed = mixHash(seed + 31L)
            val r2 = hashFloat(seed)
            seed = mixHash(seed + 47L)
            val r3 = hashFloat(seed)
            seed = mixHash(seed + 61L)
            val r4 = hashFloat(seed)
            seed = mixHash(seed + 79L)
            val r5 = hashFloat(seed)

            // Stratified sub-cell placement so stalks spread naturally without clumping
            val cellX = if (count >= 2) (idx and 1) * 0.44f else 0.0f
            val cellZ = if (count >= 3) ((idx shr 1) and 1) * 0.44f else 0.0f
            val span = if (count >= 2) 0.38f else 0.76f
            val ox = (0.09f + cellX + r0 * span).coerceIn(0.08f, 0.92f)
            val oz = (0.09f + cellZ + r1 * span).coerceIn(0.08f, 0.92f)

            val height = 0.34f + r2 * 0.25f
            val radius = 0.155f + r3 * 0.065f
            val yaw = r4 * TWO_PI
            val leanAngle = r5 * TWO_PI
            val leanMag = 0.025f + r2 * 0.045f

            Stalk(
                ox = ox,
                oz = oz,
                height = height,
                radius = radius,
                yawCos = cos(yaw),
                yawSin = sin(yaw),
                leanX = cos(leanAngle) * leanMag,
                leanZ = sin(leanAngle) * leanMag,
                phase = r0 * TWO_PI,
                dyeThreshold = r5,
                mixRed = r3 > 0.48f,
            )
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val player = mc.player ?: return@handler
        val nowNanos = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.016f else ((nowNanos - lastFrameNanos) * 1e-9).toFloat().coerceIn(0.001f, 0.08f)
        lastFrameNanos = nowNanos
        simTimeSec += dt.toDouble()

        pruneBloodZones()
        updateDriftingPetals(dt)

        if (blockClusters.isEmpty() && driftingPetals.isEmpty()) return@handler

        val camPos = event.camera.position()
        val lookVec = event.camera.forwardVector()
        val lookX = lookVec.x()
        val lookY = lookVec.y()
        val lookZ = lookVec.z()

        val playerX = Mth.lerp(event.partialTicks.toDouble(), player.xo, player.x)
        val playerY = Mth.lerp(event.partialTicks.toDouble(), player.yo, player.y)
        val playerZ = Mth.lerp(event.partialTicks.toDouble(), player.zo, player.z)

        val maxDist = range.toFloat() + 1.5f
        val maxDistSq = maxDist * maxDist
        val fadeStart = max(4f, maxDist - 4.0f)
        val fadeInv = 1f / max(0.5f, maxDist - fadeStart)
        val timeF = simTimeSec.toFloat()
        val wSpeed = windSpeed
        val wStr = windStrength
        val scl = scale

        val whiteBase = whiteColor
        val crimsonBase = crimsonColor
        val stemBase = stemColor

        event.renderEnvironment {
            drawCustomMesh(ClientRenderPipelines.triangles(noDepthTest = false)) { pose ->
                val iter = blockClusters.long2ObjectEntrySet().fastIterator()
                while (iter.hasNext()) {
                    val cluster = iter.next().value
                    val cwx = cluster.bx + 0.5
                    val cwy = cluster.topY.toDouble()
                    val cwz = cluster.bz + 0.5

                    val rx = (cwx - camPos.x).toFloat()
                    val ry = (cwy - camPos.y).toFloat()
                    val rz = (cwz - camPos.z).toFloat()
                    val distSq = rx * rx + ry * ry + rz * rz
                    if (distSq > maxDistSq) continue

                    // Fast generous frustum cone cull (keeps flowers right beside/under camera)
                    if (distSq > 6.25f) {
                        val invD = 1f / sqrt(distSq)
                        val dot = (rx * lookX + ry * lookY + rz * lookZ) * invD
                        if (dot < -0.18f) continue
                    }

                    val dist = sqrt(distSq)
                    val distAlpha = if (dist <= fadeStart) 1f else ((maxDist - dist) * fadeInv).coerceIn(0f, 1f)
                    if (distAlpha <= 0.02f) continue

                    val lod = when {
                        dist < 10.5f -> 0
                        dist < 19.5f -> 1
                        else -> 2
                    }

                    val stalks = cluster.stalks
                    for (i in stalks.indices) {
                        val stalk = stalks[i]
                        val wx = cluster.bx + stalk.ox
                        val wy = cluster.topY
                        val wz = cluster.bz + stalk.oz

                        // Traveling wind wave + per-stalk flutter
                        val wave = sin(wx * 0.44f + wz * 0.31f - timeF * wSpeed * 1.9f)
                        val micro = sin(timeF * (1.7f + wSpeed * 0.9f) + stalk.phase)
                        var swayX = stalk.leanX + (wave * 0.062f + micro * 0.018f) * wStr
                        var swayZ = stalk.leanZ + (cos(wx * 0.33f - wz * 0.41f + timeF * wSpeed * 1.5f) * 0.048f + micro * 0.015f) * wStr

                        // Subtle organic parting right beneath the player's footsteps
                        if (footParting) {
                            val pdx = wx - playerX.toFloat()
                            val pdy = wy - playerY.toFloat()
                            val pdz = wz - playerZ.toFloat()
                            if (pdy > -0.7f && pdy < 1.2f) {
                                val pDistSq = pdx * pdx + pdz * pdz
                                if (pDistSq > 0.0004f && pDistSq < 0.78f) {
                                    val pDist = sqrt(pDistSq)
                                    val push = (1f - pDist / 0.88f) * 0.24f
                                    swayX += (pdx / pDist) * push
                                    swayZ += (pdz / pDist) * push
                                }
                            }
                        }

                        val dyeFactor = resolveStalkDye(wx.toDouble(), wy.toDouble(), wz.toDouble(), stalk)

                        emitSpiderLily(
                            pose = pose,
                            bx = (wx - camPos.x).toFloat(),
                            by = (wy - camPos.y).toFloat(),
                            bz = (wz - camPos.z).toFloat(),
                            height = stalk.height * scl,
                            radius = stalk.radius * scl,
                            yawCos = stalk.yawCos,
                            yawSin = stalk.yawSin,
                            swayX = swayX * scl,
                            swayZ = swayZ * scl,
                            dye = dyeFactor,
                            light = cluster.lightFactor,
                            alpha = distAlpha,
                            lod = lod,
                            whiteBase = whiteBase,
                            crimsonBase = crimsonBase,
                            stemBase = stemBase,
                        )
                    }
                }

                // Render floating wind-carried spider lily petals
                if (floatingPetals && driftingPetals.isNotEmpty()) {
                    for (i in driftingPetals.indices) {
                        val p = driftingPetals[i]
                        val lifeRatio = (p.ageSec / p.maxAgeSec).coerceIn(0f, 1f)
                        val pAlpha = sin(lifeRatio * PI.toFloat()).coerceIn(0f, 1f) * 0.92f
                        if (pAlpha <= 0.02f) continue

                        val px = (p.x - camPos.x).toFloat()
                        val py = (p.y - camPos.y).toFloat()
                        val pz = (p.z - camPos.z).toFloat()

                        val col = blendPetalColor(whiteBase, crimsonBase, p.crimson, 1.0f, pAlpha)
                        val tipCol = blendPetalColor(whiteBase, crimsonBase, p.crimson, 0.82f, pAlpha * 0.75f)
                        val c = cos(p.rot)
                        val s = sin(p.rot)
                        val len = p.size * 2.2f
                        val w = p.size * 0.58f

                        val ax = px - c * len * 0.5f
                        val ay = py - s * len * 0.25f
                        val az = pz - s * len * 0.5f

                        val bx = px + c * len * 0.5f
                        val by = py + s * len * 0.25f
                        val bz = pz + s * len * 0.5f

                        val nx = -s * w
                        val ny = c * w * 0.65f
                        val nz = c * w

                        // Slender diamond petal
                        tri(pose, ax, ay, az, col, px + nx, py + ny, pz + nz, col, bx, by, bz, tipCol)
                        tri(pose, ax, ay, az, col, bx, by, bz, tipCol, px - nx, py - ny, pz - nz, col)
                    }
                }
            }
        }
    }

    private fun pruneBloodZones() {
        val now = simTimeSec
        val totalLife = dyeDuration.toDouble() + 5.0
        var i = bloodZones.size - 1
        while (i >= 0) {
            if (fadeBack && now - bloodZones[i].createdSec > totalLife) {
                bloodZones.removeAt(i)
            }
            i--
        }
    }

    private fun updateDriftingPetals(dt: Float) {
        val timeF = simTimeSec.toFloat()
        var i = driftingPetals.size - 1
        while (i >= 0) {
            val p = driftingPetals[i]
            p.ageSec += dt
            if (p.ageSec >= p.maxAgeSec) {
                driftingPetals.removeAt(i)
            } else {
                val flutter = sin(timeF * 3.1f + p.rot) * 0.18
                p.x += (p.vx + flutter) * dt
                p.y += p.vy * dt
                p.z += (p.vz + cos(timeF * 2.5f + p.rot) * 0.14) * dt
                p.vy *= exp(-0.55 * dt)
                p.vy += 0.04 * dt
                p.rot += p.rotSpeed * dt
            }
            i--
        }
    }

    private fun resolveStalkDye(wx: Double, wy: Double, wz: Double, stalk: Stalk): Float {
        return when (colorMode) {
            ColorMode.PURE_WHITE -> 0f
            ColorMode.PURE_RED -> 1f
            ColorMode.MIXED -> if (stalk.mixRed) 1f else 0f
            ColorMode.BLOOD_DYE -> computeBloodInfluence(wx, wy, wz, stalk.dyeThreshold)
        }
    }

    private fun computeBloodInfluence(wx: Double, wy: Double, wz: Double, stalkThreshold: Float): Float {
        if (bloodZones.isEmpty()) return 0f
        val now = simTimeSec
        val holdSec = dyeDuration.toDouble()
        val fadeSec = 5.0

        // Organic spatial patch noise so crimson blooms look like scattered blood-soaked clusters
        val patchNoise = 0.5f + 0.28f * sin(wx * 0.85 + wz * 0.62).toFloat() +
            0.22f * cos(wx * 1.41 - wz * 1.18).toFloat()

        var best = 0f
        for (i in bloodZones.indices) {
            val z = bloodZones[i]
            val age = (now - z.createdSec).toFloat().coerceAtLeast(0f)
            val currentRadius = min(z.maxRadius, 0.65f + age * z.spreadSpeed)

            val dx = (wx - z.x).toFloat()
            val dy = (wy - z.y).toFloat() * 0.65f
            val dz = (wz - z.z).toFloat()
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > currentRadius * currentRadius) continue

            val dist = sqrt(distSq)
            val radial = 1f - (dist / max(0.25f, currentRadius))

            val timeFade = if (!fadeBack || age <= holdSec) {
                1f
            } else {
                (1.0 - (age - holdSec) / fadeSec).toFloat().coerceIn(0f, 1f)
            }

            // Inner core is solidly crimson; outer halo organically mixes crimson & pure-white stalks
            val raw = (radial * 1.45f * z.intensity + patchNoise * 0.42f - stalkThreshold * 0.58f) * timeFade
            val v = smoothstep(0.08f, 0.52f, raw)
            if (v > best) {
                best = v
                if (best >= 0.995f) return 1f
            }
        }
        return best
    }

    /**
     * Emits a complete 3D botanical Spider Lily (*Lycoris radiata*) in camera-relative coordinates:
     * - Slender crossed 2-segment curving green stem
     * - 6 radial recurved star-like petals arching up then sweeping outward & downward
     * - 6 elongated sweeping upturned stamens radiating past the petals with glowing anther tips
     */
    private fun VertexConsumer.emitSpiderLily(
        pose: PoseStack.Pose,
        bx: Float,
        by: Float,
        bz: Float,
        height: Float,
        radius: Float,
        yawCos: Float,
        yawSin: Float,
        swayX: Float,
        swayZ: Float,
        dye: Float,
        light: Float,
        alpha: Float,
        lod: Int,
        whiteBase: Color4b,
        crimsonBase: Color4b,
        stemBase: Color4b,
    ) {
        // Stem base -> mid -> crown
        val midX = bx + swayX * 0.34f
        val midY = by + height * 0.52f
        val midZ = bz + swayZ * 0.34f

        val topX = bx + swayX
        val topY = by + height
        val topZ = bz + swayZ

        val stemRootCol = tintColor(stemBase, 0.58f * light, alpha)
        val stemMidCol = tintColor(stemBase, 0.86f * light, alpha)
        val stemTopCol = tintColor(stemBase, 1.06f * light, alpha)

        val swBase = 0.015f * (radius / 0.18f)
        val swTop = swBase * 0.65f

        // Two crossed stem ribbons for crisp 3D volume from every angle
        if (lod <= 1) {
            emitStemRibbon(pose, bx, by, bz, midX, midY, midZ, topX, topY, topZ, yawCos * swBase, yawSin * swBase, yawCos * swTop, yawSin * swTop, stemRootCol, stemMidCol, stemTopCol)
            emitStemRibbon(pose, bx, by, bz, midX, midY, midZ, topX, topY, topZ, -yawSin * swBase, yawCos * swBase, -yawSin * swTop, yawCos * swTop, stemRootCol, stemMidCol, stemTopCol)
        } else {
            // Far LOD: single-segment crossed stem
            quad(
                pose,
                bx - yawCos * swBase, by, bz - yawSin * swBase, stemRootCol,
                bx + yawCos * swBase, by, bz + yawSin * swBase, stemRootCol,
                topX + yawCos * swTop, topY, topZ + yawSin * swTop, stemTopCol,
                topX - yawCos * swTop, topY, topZ - yawSin * swTop, stemTopCol,
            )
        }

        // Flower palette: luminous core, vibrant mid-petal, deeper recurved tip, radiant stamen anther
        val coreCol = blendPetalColor(whiteBase, crimsonBase, dye, (1.06f * light).coerceAtMost(1.15f), alpha)
        val midCol = blendPetalColor(whiteBase, crimsonBase, dye, 0.96f * light, alpha)
        val tipCol = blendPetalColor(whiteBase, crimsonBase, dye, (if (dye > 0.3f) 0.72f else 0.86f) * light, alpha * 0.95f)
        val stamenBaseCol = blendStamenColor(whiteBase, crimsonBase, dye, 0.98f * light, alpha * 0.92f)
        val antherCol = blendAntherColor(dye, light, alpha)

        val petalCount = if (lod == 2) 4 else 6
        val step = if (lod == 2) 1 else 1

        // 6 radial recurved petals
        for (p in 0 until petalCount step step) {
            val idx = if (lod == 2) (p * 3) % 6 else p
            val lc = PETAL_COS[idx]
            val ls = PETAL_SIN[idx]
            val dx = lc * yawCos - ls * yawSin
            val dz = lc * yawSin + ls * yawCos
            val tx = -dz
            val tz = dx

            // Slight alternating crown lift gives lush natural botanical depth
            val altLift = if ((p and 1) == 0) 1.08f else 0.90f

            if (lod == 0) {
                // Full 3-segment gracefully arched + recurved Spider Lily petal
                val r1 = radius * 0.34f
                val y1 = radius * 0.30f * altLift
                val w1 = radius * 0.145f

                val r2 = radius * 0.74f
                val y2 = radius * 0.14f * altLift
                val w2 = radius * 0.130f

                val r3 = radius * 1.06f
                val y3 = -radius * 0.19f * altLift

                val p1x = topX + dx * r1
                val p1y = topY + y1
                val p1z = topZ + dz * r1

                val p2x = topX + dx * r2
                val p2y = topY + y2
                val p2z = topZ + dz * r2

                val p3x = topX + dx * r3
                val p3y = topY + y3
                val p3z = topZ + dz * r3

                // Inner calyx-to-arch triangle fan
                tri(
                    pose,
                    topX, topY, topZ, coreCol,
                    p1x - tx * w1, p1y, p1z - tz * w1, coreCol,
                    p1x + tx * w1, p1y, p1z + tz * w1, coreCol,
                )
                // Mid flared petal arch
                quad(
                    pose,
                    p1x - tx * w1, p1y, p1z - tz * w1, coreCol,
                    p1x + tx * w1, p1y, p1z + tz * w1, coreCol,
                    p2x + tx * w2, p2y, p2z + tz * w2, midCol,
                    p2x - tx * w2, p2y, p2z - tz * w2, midCol,
                )
                // Tapered recurved downward petal tip
                tri(
                    pose,
                    p2x - tx * w2, p2y, p2z - tz * w2, midCol,
                    p2x + tx * w2, p2y, p2z + tz * w2, midCol,
                    p3x, p3y, p3z, tipCol,
                )
            } else {
                // Mid/Far LOD: crisp 2-segment recurved star petal
                val r1 = radius * 0.52f
                val y1 = radius * 0.22f * altLift
                val w1 = radius * 0.14f
                val r2 = radius * 1.02f
                val y2 = -radius * 0.14f * altLift

                val p1x = topX + dx * r1
                val p1y = topY + y1
                val p1z = topZ + dz * r1
                val p2x = topX + dx * r2
                val p2y = topY + y2
                val p2z = topZ + dz * r2

                tri(
                    pose,
                    topX, topY, topZ, coreCol,
                    p1x - tx * w1, p1y, p1z - tz * w1, midCol,
                    p1x + tx * w1, p1y, p1z + tz * w1, midCol,
                )
                tri(
                    pose,
                    p1x - tx * w1, p1y, p1z - tz * w1, midCol,
                    p1x + tx * w1, p1y, p1z + tz * w1, midCol,
                    p2x, p2y, p2z, tipCol,
                )
            }
        }

        // Signature sweeping upturned stamens extending past the petals!
        if (lod <= 1) {
            val stamenStep = if (lod == 0) 1 else 2
            val filW = radius * 0.026f
            val tipW = radius * 0.015f

            for (s in 0 until 6 step stamenStep) {
                val lc = STAMEN_COS[s]
                val ls = STAMEN_SIN[s]
                val dx = lc * yawCos - ls * yawSin
                val dz = lc * yawSin + ls * yawCos
                val tx = -dz
                val tz = dx

                val reach = radius * (if ((s and 1) == 0) 1.54f else 1.38f)
                val m1x = topX + dx * (reach * 0.56f)
                val m1y = topY + radius * 0.36f
                val m1z = topZ + dz * (reach * 0.56f)

                val tipX = topX + dx * reach
                val tipY = topY + radius * (if ((s and 1) == 0) 0.88f else 0.74f)
                val tipZ = topZ + dz * reach

                // Curved slender filament
                quad(
                    pose,
                    topX - tx * filW, topY + radius * 0.04f, topZ - tz * filW, stamenBaseCol,
                    topX + tx * filW, topY + radius * 0.04f, topZ + tz * filW, stamenBaseCol,
                    m1x + tx * tipW, m1y, m1z + tz * tipW, stamenBaseCol,
                    m1x - tx * tipW, m1y, m1z - tz * tipW, stamenBaseCol,
                )
                tri(
                    pose,
                    m1x - tx * tipW, m1y, m1z - tz * tipW, stamenBaseCol,
                    m1x + tx * tipW, m1y, m1z + tz * tipW, stamenBaseCol,
                    tipX, tipY, tipZ, antherCol,
                )

                // Tiny luminous anther bead at upturned tip (Near LOD)
                if (lod == 0) {
                    val b = radius * 0.036f
                    tri(
                        pose,
                        tipX - tx * b, tipY, tipZ - tz * b, antherCol,
                        tipX + tx * b, tipY, tipZ + tz * b, antherCol,
                        tipX + dx * b * 0.7f, tipY + b * 1.15f, tipZ + dz * b * 0.7f, antherCol,
                    )
                }
            }
        }
    }

    private fun VertexConsumer.emitStemRibbon(
        pose: PoseStack.Pose,
        bx: Float, by: Float, bz: Float,
        mx: Float, my: Float, mz: Float,
        tx: Float, ty: Float, tz: Float,
        ox0: Float, oz0: Float,
        ox1: Float, oz1: Float,
        c0: Int, c1: Int, c2: Int,
    ) {
        val oxM = (ox0 + ox1) * 0.5f
        val ozM = (oz0 + oz1) * 0.5f
        quad(
            pose,
            bx - ox0, by, bz - oz0, c0,
            bx + ox0, by, bz + oz0, c0,
            mx + oxM, my, mz + ozM, c1,
            mx - oxM, my, mz - ozM, c1,
        )
        quad(
            pose,
            mx - oxM, my, mz - ozM, c1,
            mx + oxM, my, mz + ozM, c1,
            tx + ox1, ty, tz + oz1, c2,
            tx - ox1, ty, tz - oz1, c2,
        )
    }

    private fun VertexConsumer.tri(
        pose: PoseStack.Pose,
        x0: Float, y0: Float, z0: Float, c0: Int,
        x1: Float, y1: Float, z1: Float, c1: Int,
        x2: Float, y2: Float, z2: Float, c2: Int,
    ) {
        addVertex(pose, x0, y0, z0).setColor(c0)
        addVertex(pose, x1, y1, z1).setColor(c1)
        addVertex(pose, x2, y2, z2).setColor(c2)
    }

    private fun VertexConsumer.quad(
        pose: PoseStack.Pose,
        x0: Float, y0: Float, z0: Float, c0: Int,
        x1: Float, y1: Float, z1: Float, c1: Int,
        x2: Float, y2: Float, z2: Float, c2: Int,
        x3: Float, y3: Float, z3: Float, c3: Int,
    ) {
        addVertex(pose, x0, y0, z0).setColor(c0)
        addVertex(pose, x1, y1, z1).setColor(c1)
        addVertex(pose, x2, y2, z2).setColor(c2)

        addVertex(pose, x0, y0, z0).setColor(c0)
        addVertex(pose, x2, y2, z2).setColor(c2)
        addVertex(pose, x3, y3, z3).setColor(c3)
    }

    private fun tintColor(base: Color4b, mul: Float, alpha: Float): Int {
        val a = (base.a * alpha).toInt().coerceIn(0, 255)
        val r = (base.r * mul).toInt().coerceIn(0, 255)
        val g = (base.g * mul).toInt().coerceIn(0, 255)
        val b = (base.b * mul).toInt().coerceIn(0, 255)
        return ARGB.color(a, r, g, b)
    }

    private fun blendPetalColor(w: Color4b, c: Color4b, dye: Float, mul: Float, alpha: Float): Int {
        val inv = 1f - dye
        val r = ((w.r * inv + c.r * dye) * mul).toInt().coerceIn(0, 255)
        val g = ((w.g * inv + c.g * dye) * mul).toInt().coerceIn(0, 255)
        val b = ((w.b * inv + c.b * dye) * mul).toInt().coerceIn(0, 255)
        val a = (255f * alpha).toInt().coerceIn(0, 255)
        return ARGB.color(a, r, g, b)
    }

    private fun blendStamenColor(w: Color4b, c: Color4b, dye: Float, mul: Float, alpha: Float): Int {
        val inv = 1f - dye
        val r = ((w.r * inv + min(255f, c.r * 1.15f) * dye) * mul).toInt().coerceIn(0, 255)
        val g = ((w.g * inv + min(255f, c.g * 2.1f + 35f) * dye) * mul).toInt().coerceIn(0, 255)
        val b = ((w.b * inv + min(255f, c.b * 1.6f + 30f) * dye) * mul).toInt().coerceIn(0, 255)
        val a = (255f * alpha).toInt().coerceIn(0, 255)
        return ARGB.color(a, r, g, b)
    }

    private fun blendAntherColor(dye: Float, light: Float, alpha: Float): Int {
        val inv = 1f - dye
        val r = ((255f * inv + 255f * dye) * light).toInt().coerceIn(0, 255)
        val g = ((246f * inv + 132f * dye) * light).toInt().coerceIn(0, 255)
        val b = ((216f * inv + 148f * dye) * light).toInt().coerceIn(0, 255)
        val a = (255f * alpha).toInt().coerceIn(0, 255)
        return ARGB.color(a, r, g, b)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun absInt(v: Int): Int = if (v < 0) -v else v

    private fun mixHash(z0: Long): Long {
        var z = z0 + 0x9E3779B97F4A7C15UL.toLong()
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        return z xor (z ushr 31)
    }

    private fun hashFloat(h: Long): Float = ((h ushr 40) and 0xFFFFFFL).toFloat() / 16777216.0f
}
