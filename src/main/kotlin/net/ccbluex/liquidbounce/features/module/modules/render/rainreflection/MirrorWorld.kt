package net.ccbluex.liquidbounce.features.module.modules.render.rainreflection

import com.mojang.blaze3d.systems.RenderSystem
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.RandomSource
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.material.Fluids
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.roundToInt

/** A rolling world-aligned cache of 8x6x8 sections, including overhangs and interior voids.
 * A section is a 256 x 16 tile. The 16 x 4 tile below it stores occupancy of 4^3 bricks.
 * Section offsets are absolute modulo the dimensions, not relative to the local player.
 * Upload only changed tiles, never force a chunk load. Texture swaps invalidate the UV palette. */
internal class MirrorWorld : MinecraftShortcuts, AutoCloseable {
    private class Page {
        var x = Int.MIN_VALUE; var y = 0; var z = 0
        var signature = 0L
        var refresh = true
        var checkedAt = Long.MIN_VALUE
    }
    private val pages = Array(8*6*8) { Page() }
    private val order = pages.indices.sortedBy { i ->
        val x = (i and 7) - 4; val z = ((i shr 3) and 7) - 4; val y = (i shr 6)-3
        x*x + z*z + y*y*2
    }.toIntArray()
    private val words = ByteBuffer.allocateDirect(4096*4).order(ByteOrder.LITTLE_ENDIAN)
    private val coarse = ByteBuffer.allocateDirect(64*4).order(ByteOrder.LITTLE_ENDIAN)
    private val air = ByteBuffer.allocateDirect(4096*4)
    private val emptyMask = ByteBuffer.allocateDirect(64*4)
    val cells = DynamicTexture("Rain: 3D mirror cache", 2048, 768+192, true)
    val palette = DynamicTexture("Rain: face material table", 1024, 256, true)
    private val blockIds = IntArray(131072) { -1 }
    private var entries = 1
    private var changed = true
    private val models = mc.modelManager.blockStateModelSet
    private val parts = ArrayList<BlockStateModelPart>(8)
    private val source = RandomSource.create(42L)
    private val pos = BlockPos.MutableBlockPos()
    private val dirs = Direction.entries
    private val skyMask = IntArray(256)
    private var lastTime = Long.MIN_VALUE
    private var cursor = 0
    var baseX = 0; private set
    var baseY = 0; private set
    var baseZ = 0; private set
    val valid get() = mc.modelManager.blockStateModelSet === models

    init { cells.upload() }

    override fun close() { palette.close(); cells.close() }

    private fun slot(x: Int, y: Int, z: Int) = (x and 7) + (z and 7)*8 + Math.floorMod(y, 6)*64
    fun mark(p: BlockPos) {
        val x = p.x shr 4; val z = p.z shr 4
        if (ModuleRainReflections.skyExposedOnly) {
            for (y in 0..5) pages[slot(x,y,z)].refresh = true
        } else pages[slot(x,p.y shr 4,z)].refresh = true
    }

    private fun write(slot: Int, occupied: Boolean) {
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        val x = slot and 7; val y = slot shr 3
        encoder.writeToTexture(cells.texture, if (occupied) words else air, 0, 0, x*256, y*16, 256, 16)
        encoder.writeToTexture(cells.texture, if (occupied) coarse else emptyMask, 0, 0, x*16, 768+y*4, 16, 4)
    }

    fun update(level: ClientLevel, x: Double, y: Double, z: Double) {
        val cx = (floor(x).toInt() shr 4) - 4
        val cy = (floor(y).toInt() shr 4) - 3
        val cz = (floor(z).toInt() shr 4) - 4
        val tick = level.gameTime
        val first = lastTime == Long.MIN_VALUE
        val shifted = cx*16 != baseX || cy*16 != baseY || cz*16 != baseZ
        if (!first && !shifted && lastTime == tick) return
        lastTime = tick; baseX = cx*16; baseY = cy*16; baseZ = cz*16
        val budget = ModuleRainReflections.updateBudget
        var remaining = if (first) maxOf(32, budget) else budget
        // Invalidate old coordinates immediately. Empty or missing sections do not cost a scan.
        for (i in order) {
            val sx = cx+(i and 7); val sz = cz+((i shr 3) and 7); val sy = cy+(i shr 6)
            val index = slot(sx,sy,sz)
            val page = pages[index]
            if (page.x != sx || page.y != sy || page.z != sz) {
                if (page.signature != 0L) write(index, false)
                page.x=sx; page.y=sy; page.z=sz; page.signature=0L; page.refresh=true
            }
            if (!page.refresh || remaining <= 0) continue
            if (rebuild(level, page, index, tick)) remaining--
        }
        // Bound idle work as well. Covers chunk arrivals and multi-block changes without events.
        var tried = 0
        remaining = minOf(remaining, 5)
        while (remaining > 0 && tried++ < pages.size) {
            val index = cursor
            cursor = (cursor+1) % pages.size
            val page = pages[index]
            if (tick - page.checkedAt < 16L) continue
            if (rebuild(level, page, index, tick)) remaining--
        }
        if (changed) { palette.upload(); changed = false }
    }

    private fun rebuild(level: ClientLevel, page: Page, slot: Int, tick: Long): Boolean {
        page.checkedAt = tick; page.refresh = false
        val chunk = level.chunkSource.getChunk(page.x, page.z, ChunkStatus.FULL, false)
        val section = chunk?.sections?.getOrNull(chunk.getSectionIndexFromSectionY(page.y))
        if (chunk == null || section == null || section.hasOnlyAir()) {
            if (page.signature != 0L) write(slot, false)
            page.signature = 0L
            return false
        }
        val baseX = page.x*16; val baseY = page.y*16; val baseZ = page.z*16
        val exposure = ModuleRainReflections.skyExposedOnly && level.dimensionType().hasSkyLight()
        val biome = ModuleRainReflections.checkBiome
        if (exposure || biome) wetColumns(level, chunk, baseX, baseY, baseZ, exposure, biome)
        for (i in 0 until 64) coarse.putInt(i*4, 0)
        var hash = 1469598103934665603L
        var any = false
        for (y in 0..15) for (z in 0..15) for (x in 0..15) {
            val state = section.getBlockState(x,y,z)
            var word = 0
            if (!state.isAir) {
                val key = Block.getId(state)
                if (key in blockIds.indices) {
                    var flags = blockIds[key]
                    if (flags == -1) {
                        pos.set(baseX+x,baseY+y,baseZ+z)
                        flags = material(level, state)
                        blockIds[key] = flags
                    }
                    if (flags != 0) {
                        word = flags
                        if ((!exposure && !biome) || y >= skyMask[z*16+x]) word = word or (2 shl 24)
                        coarse.putInt(((x shr 2) + (z shr 2)*4 + (y shr 2)*16)*4, 255)
                        any = true
                    }
                }
            }
            words.putInt(((y shl 8) + (z shl 4) + x)*4, word)
            hash = (hash xor word.toLong()) * 1099511628211L
        }
        val signature = if (any) hash or 1L else 0L
        if (signature != page.signature) { write(slot, any); page.signature = signature }
        return true
    }

    private fun wetColumns(level: ClientLevel, chunk: LevelChunk, x0: Int, y0: Int, z0: Int,
                           exposure: Boolean, biome: Boolean) {
        for (z in 0..15) for (x in 0..15) {
            val top = if (exposure) chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x+x0, z+z0) else y0
            pos.set(x+x0, top+1, z+z0)
            val wet = !biome || level.getBiome(pos).value().getPrecipitationAt(pos, level.seaLevel) == Biome.Precipitation.RAIN
            skyMask[z*16+x] = if (wet) top-y0 else 99
        }
    }

    private fun uv(u: Float,v: Float) = (u*65535f).roundToInt().coerceIn(0,65535) or
        ((v*65535f).roundToInt().coerceIn(0,65535) shl 16)
    private fun coord(d: Double) = (d*255).roundToInt().coerceIn(0,255)
    private fun packed(x: Double, y: Double, z: Double) = coord(x) or (coord(y) shl 8) or (coord(z) shl 16)

    // Palette record: 12 texels for 6 UV pairs, 2 for a local bound, tint and emission.
    // Direction ordinal: -Y, +Y, -Z, +Z, -X, +X. Non-cubes keep their own bounds.
    private fun material(level: ClientLevel, state: BlockState): Int {
        val water = state.fluidState.type.let { it === Fluids.WATER || it === Fluids.FLOWING_WATER } &&
            state.getCollisionShape(level,pos).isEmpty
        if (water) return 1 shl 24
        val shape = state.getShape(level, pos)
        if (shape.isEmpty || entries >= 16384) return 0
        val bounds = shape.bounds()
        val id = entries++
        val px = (id and 63) * 16; val py = id shr 6
        val image = palette.pixels
        val model = models.get(state)
        parts.clear(); source.setSeed(42L); model.collectParts(source,parts)
        var tint = 0xFFFFFF
        var tintedFaces = 0
        for (dir in dirs) {
            var sprite = model.particleMaterial().sprite()
            for (part in parts) {
                val quad = part.getQuads(dir).firstOrNull() ?: part.getQuads(null).firstOrNull { it.direction() == dir } ?: continue
                val face = quad.materialInfo()
                sprite = face.sprite()
                if (face.tintIndex() >= 0) {
                    tint = mc.blockColors.getTintSource(state, face.tintIndex())?.colorInWorld(state,level,pos) ?: 0xffffff
                    tintedFaces = tintedFaces or (1 shl dir.ordinal)
                }
                break
            }
            image.setPixelABGR(px + dir.ordinal*2, py, uv(sprite.u0,sprite.v0))
            image.setPixelABGR(px + dir.ordinal*2+1, py, uv(sprite.u1,sprite.v1))
        }
        image.setPixelABGR(px+12,py,packed(bounds.minX,bounds.minY,bounds.minZ))
        image.setPixelABGR(px+13,py,packed(bounds.maxX,bounds.maxY,bounds.maxZ))
        image.setPixel(px+14, py, (tintedFaces shl 24) or (tint and 0xFFFFFF))
        changed = true
        val partial = bounds.minX > 0 || bounds.minY > 0 || bounds.minZ > 0 || bounds.maxX < 1 || bounds.maxY < 1 || bounds.maxZ < 1
        return id or (state.lightEmission shl 16) or (if (partial) 4 shl 24 else 0)
    }
}
