package com.linger.wear.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.common.util.UnstableApi
import java.util.Random

@UnstableApi
class PermutationShuffleOrder private constructor(
    private val order: IntArray,
) : ShuffleOrder {

    private val positions: IntArray = IntArray(order.size).also { inverse ->
        order.forEachIndexed { position, index -> inverse[index] = position }
    }

    override fun getLength(): Int = order.size

    override fun getNextIndex(index: Int): Int {
        if (index < 0 || index >= order.size) return C.INDEX_UNSET
        val position = positions[index] + 1
        return if (position < order.size) order[position] else C.INDEX_UNSET
    }

    override fun getPreviousIndex(index: Int): Int {
        if (index < 0 || index >= order.size) return C.INDEX_UNSET
        val position = positions[index] - 1
        return if (position >= 0) order[position] else C.INDEX_UNSET
    }

    override fun getLastIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.last()

    override fun getFirstIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.first()

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        if (insertionCount <= 0) return this
        val shifted = order.map { if (it >= insertionIndex) it + insertionCount else it }
            .toMutableList()
        val random = Random()
        repeat(insertionCount) { offset ->
            val index = insertionIndex + offset
            shifted.add(random.nextInt(shifted.size + 1), index)
        }
        return PermutationShuffleOrder(shifted.toIntArray())
    }

    override fun cloneAndMove(
        indexFrom: Int,
        indexToExclusive: Int,
        newIndexFrom: Int,
    ): ShuffleOrder {
        if (indexFrom == newIndexFrom) return this
        val span = indexToExclusive - indexFrom
        if (span <= 0) return this

        fun remap(index: Int): Int = when {
            index in indexFrom until indexToExclusive -> newIndexFrom + (index - indexFrom)
            newIndexFrom < indexFrom && index in newIndexFrom until indexFrom -> index + span
            newIndexFrom > indexFrom && index in indexToExclusive until newIndexFrom + span -> index - span
            else -> index
        }
        return PermutationShuffleOrder(IntArray(order.size) { remap(order[it]) })
    }

    override fun cloneAndSet(insertionCount: Int, startIndex: Int): ShuffleOrder =
        create(insertionCount, startIndex)

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder {
        if (indexFrom >= indexToExclusive) return this
        val span = indexToExclusive - indexFrom
        val remaining = IntArray(order.size - span)
        var cursor = 0
        for (index in order) {
            if (index < indexFrom) remaining[cursor++] = index
            else if (index >= indexToExclusive) remaining[cursor++] = index - span
        }
        return PermutationShuffleOrder(remaining)
    }

    override fun cloneAndClear(): ShuffleOrder = PermutationShuffleOrder(IntArray(0))

    internal fun indices(): List<Int> = order.asList()

    fun toCsv(): String = order.joinToString(",")

    override fun equals(other: Any?): Boolean =
        other is PermutationShuffleOrder && order.contentEquals(other.order)

    override fun hashCode(): Int = order.contentHashCode()

    override fun toString(): String = "PermutationShuffleOrder(${toCsv()})"

    companion object {
        fun create(length: Int, firstIndex: Int = C.INDEX_UNSET): PermutationShuffleOrder {
            if (length <= 0) return PermutationShuffleOrder(IntArray(0))
            val values = IntArray(length) { it }
            val shuffleStart = if (firstIndex in values.indices) {
                values[0] = firstIndex
                values[firstIndex] = 0
                1
            } else 0
            val random = kotlin.random.Random.Default
            for (position in values.lastIndex downTo shuffleStart + 1) {
                val other = random.nextInt(shuffleStart, position + 1)
                val previous = values[other]
                values[other] = values[position]
                values[position] = previous
            }
            return PermutationShuffleOrder(values)
        }

        fun insert(
            existing: List<Int>,
            rawInsertion: Int,
            orderInsertion: Int,
            count: Int,
        ): PermutationShuffleOrder = PermutationShuffleOrder(IntArray(existing.size + count) { position ->
            if (position >= orderInsertion && position < orderInsertion + count) {
                rawInsertion + position - orderInsertion
            } else {
                val previous = existing[if (position < orderInsertion) position else position - count]
                if (previous >= rawInsertion) previous + count else previous
            }
        })

        fun fromCsv(csv: String?): PermutationShuffleOrder? {
            if (csv.isNullOrBlank()) return null
            val fields = csv.split(',')
            val values = IntArray(fields.size)
            val seen = BooleanArray(fields.size)
            fields.forEachIndexed { position, field ->
                val index = field.trim().toIntOrNull() ?: return null
                if (index !in values.indices || seen[index]) return null
                seen[index] = true
                values[position] = index
            }
            return PermutationShuffleOrder(values)
        }
    }
}
