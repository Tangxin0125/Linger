package com.linger.wear.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.collections.AbstractList

internal fun rawQueueOrder(count: Int): List<Int> = if (count <= 0) emptyList() else IdentityOrder(count)

private class IdentityOrder(override val size: Int) : AbstractList<Int>(), RandomAccess {
    override fun get(index: Int): Int {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("Index $index, size $size")
        return index
    }

    override fun equals(other: Any?): Boolean =
        if (other is IdentityOrder) size == other.size else super.equals(other)
}

object PlayOrder {
    private val _order = MutableStateFlow<List<Int>>(emptyList())
    val order: StateFlow<List<Int>> = _order.asStateFlow()

    fun publish(values: List<Int>) {
        if (_order.value != values) _order.value = values
    }

    fun clear() = publish(emptyList())
}
