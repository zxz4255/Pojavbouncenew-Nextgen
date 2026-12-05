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
@file:Suppress("MagicNumber", "ReturnCount")

package net.ccbluex.liquidbounce.features.module.modules.render.pharos

import kotlinx.atomicfu.atomic
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.player.cheststealer.features.FeatureChestAura
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleStorageESP
import net.ccbluex.liquidbounce.render.CachedMeshStorage
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.addShapeFaces
import net.ccbluex.liquidbounce.render.addShapeOutlines
import net.ccbluex.liquidbounce.render.buildMesh
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.drawGenericBlockESP
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.getDynamicTransformsUniform
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.translate
import net.ccbluex.liquidbounce.render.utils.DistanceFadeUniformValueGroup
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.render.withPush
import net.ccbluex.liquidbounce.utils.block.AbstractBlockLocationTracker
import net.ccbluex.liquidbounce.utils.block.ChunkScanner
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.cameraDistanceSq
import net.ccbluex.liquidbounce.utils.entity.interpolateCurrentPosition
import net.ccbluex.liquidbounce.utils.math.PositionedVoxelShape
import net.ccbluex.liquidbounce.utils.math.sq
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.equine.AbstractChestedHorse
import net.minecraft.world.entity.vehicle.boat.ChestBoat
import net.minecraft.world.entity.vehicle.boat.ChestRaft
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.entity.EnderChestBlockEntity
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.phys.AABB

/**
 * Integrated video2.mp4 / Pharos Chest ESP renderer owned by [ModulePharosHud].
 *
 * Renders translucent glowing mint-aqua crystal box fills with crisp edges for Chests, Barrels,
 * Ender Chests, Shulker Boxes, and storage entities using GPU-batched [CachedMeshStorage].
 * Automatically yields when standalone [ModuleStorageESP] is already active to avoid double draws.
 */
internal object PharosChestEspRenderer : EventListener {

    enum class Kind { CHEST, BARREL, ENDER_CHEST, SHULKER }

    private val dirtyFlag = atomic(true)
    private var subscribed = false

    private val blockFacesRenderState = CachedMeshStorage("PharosHUD ChestESP Faces")
    private val blockOutlinesRenderState = CachedMeshStorage("PharosHUD ChestESP Outlines")
    private val entityBoxes = mutableListOf<EntityBox>()

    @JvmRecord
    private data class EntityBox(val entity: Entity, val box: AABB, val color: Color4b)

    override val running: Boolean
        get() = ModulePharosHud.isChestEspActive() && !ModuleStorageESP.running

    fun syncSubscription() {
        val want = ModulePharosHud.isChestEspEnabled()
        if (want && !subscribed) {
            ChunkScanner.subscribe(Scanner)
            subscribed = true
            dirtyFlag.value = true
        } else if (!want && subscribed) {
            ChunkScanner.unsubscribe(Scanner)
            subscribed = false
            clearBuffers()
        }
    }

    fun markDirty() {
        dirtyFlag.value = true
    }

    fun clearBuffers() {
        blockFacesRenderState.clearStates()
        blockFacesRenderState.clearBuffers()
        blockOutlinesRenderState.clearStates()
        blockOutlinesRenderState.clearBuffers()
        entityBoxes.clear()
        dirtyFlag.value = true
    }

    private fun BlockEntity?.categorize(): Kind? = when (this) {
        is ChestBlockEntity -> Kind.CHEST
        is BarrelBlockEntity -> Kind.BARREL
        is EnderChestBlockEntity -> Kind.ENDER_CHEST
        is ShulkerBoxBlockEntity -> Kind.SHULKER
        else -> null
    }

    private fun Entity.categorizeEntity(): Kind? = when (this) {
        is AbstractMinecartContainer -> Kind.CHEST
        is ChestBoat -> Kind.CHEST
        is ChestRaft -> Kind.CHEST
        is AbstractChestedHorse -> Kind.CHEST.takeIf { hasChest() }
        else -> null
    }

    private object Scanner : AbstractBlockLocationTracker.State2BlockPos<Kind>() {
        override val shouldCallRecordBlockOnChunkUpdate: Boolean
            get() = false

        override fun chunkUpdate(chunk: LevelChunk) {
            for ((pos, blockEntity) in chunk.blockEntities) {
                blockEntity.categorize()?.let { track(pos, it) }
            }
        }

        override fun getStateFor(pos: BlockPos, state: BlockState): Kind? {
            if (!state.hasBlockEntity()) return null
            return mc.level?.getBlockEntity(pos).categorize()
        }

        override fun onUpdated() {
            dirtyFlag.value = true
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        clearBuffers()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val level = mc.level ?: return@handler
        val player = mc.player ?: return@handler

        val maxDistSq = ModulePharosHud.chestEspMaxDistance().sq()
        entityBoxes.clear()

        for (entity in level.entitiesForRendering()) {
            val kind = entity.categorizeEntity() ?: continue
            if (entity.position().cameraDistanceSq() > maxDistSq) continue
            val col = ModulePharosHud.chestEspColor(kind)
            if (col.isTransparent) continue

            val dimensions = entity.getDimensions(entity.pose)
            val d = dimensions.width.toDouble() / 2.0
            val box = AABB(-d, 0.0, -d, d, dimensions.height.toDouble(), d).inflate(0.05)
            entityBoxes.add(EntityBox(entity, box, col))
        }

        if (Scanner.isEmpty()) {
            blockFacesRenderState.clearStates()
            blockOutlinesRenderState.clearStates()
            return@handler
        }

        if (!dirtyFlag.compareAndSet(expect = true, update = false)) {
            return@handler
        }

        val hideOpened = ModulePharosHud.chestEspHideOpened()
        val shapes = buildList {
            for ((blockPos, kind) in Scanner.iterate()) {
                val col = ModulePharosHud.chestEspColor(kind)
                if (col.isTransparent) continue
                if (hideOpened && blockPos in FeatureChestAura.interactedBlocksSet) continue
                val blockState = level.getBlockState(blockPos)
                if (blockState.isAir) continue
                val shape = blockState.getShape(level, blockPos)
                add(PositionedVoxelShape(blockPos = blockPos.asLong(), key = col, shape = shape))
            }
        }

        val fillAlpha = ModulePharosHud.chestEspFillAlpha()
        val outlineEnabled = ModulePharosHud.chestEspOutline()
        val outlineAlpha = ModulePharosHud.chestEspOutlineAlpha()

        blockFacesRenderState.buildMesh(
            pipeline = ClientRenderPipelines.relativeQuads(useColor = true),
            origin = player.blockPosition(),
        ) { pose, origin ->
            for (s in shapes) {
                pose.withPush {
                    translate(s.blockPos, origin)
                    addShapeFaces(last().pose(), s.shape, s.key.alpha(fillAlpha))
                }
            }
        }

        if (outlineEnabled) {
            blockOutlinesRenderState.buildMesh(
                pipeline = ClientRenderPipelines.relativeLines(useColor = true),
                origin = player.blockPosition(),
            ) { pose, origin ->
                for (s in shapes) {
                    pose.withPush {
                        translate(s.blockPos, origin)
                        addShapeOutlines(last().pose(), s.shape, s.key.alpha(outlineAlpha))
                    }
                }
            }
        } else {
            blockOutlinesRenderState.clearStates()
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val distanceFade: DistanceFadeUniformValueGroup = ModulePharosHud.chestEspDistanceFade()
        val outlineEnabled = ModulePharosHud.chestEspOutline()

        if (outlineEnabled) {
            mc.gameRenderer.mainRenderTarget().drawGenericBlockESP(
                renderState = blockOutlinesRenderState,
                pipeline = ClientRenderPipelines.relativeLines(useColor = true),
                distanceFade = distanceFade,
            ) {
                getDynamicTransformsUniform(modelView = event.poseStack.last().pose())
            }
        }

        mc.gameRenderer.mainRenderTarget().drawGenericBlockESP(
            renderState = blockFacesRenderState,
            pipeline = ClientRenderPipelines.relativeQuads(useColor = true),
            distanceFade = distanceFade,
        ) {
            getDynamicTransformsUniform(modelView = event.poseStack.last().pose())
        }

        if (entityBoxes.isEmpty()) return@handler

        val fillAlpha = ModulePharosHud.chestEspFillAlpha()
        val outlineAlpha = ModulePharosHud.chestEspOutlineAlpha()
        event.renderEnvironment {
            for ((entity, box, color) in entityBoxes) {
                val baseColor = color.with(a = fillAlpha)
                val outlineColor = if (outlineEnabled) color.with(a = outlineAlpha) else null
                val pos = entity.interpolateCurrentPosition(event.partialTicks)
                withPositionRelativeToCamera(pos) {
                    drawBox(box, baseColor, outlineColor)
                }
            }
        }
    }
}
