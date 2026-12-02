package dev.youdroid.mobideck.testing

import kotlin.concurrent.atomics.AtomicReference

/**
 * Copy-on-write list for fakes written from a background thread and read by the test: a
 * multiplatform stand-in for `java.util.concurrent.CopyOnWriteArrayList`.
 */
class ConcurrentList<T> : AbstractList<T>() {
    private val items = AtomicReference<List<T>>(emptyList())

    override val size: Int get() = items.load().size

    override fun get(index: Int): T = items.load()[index]

    operator fun plusAssign(item: T) {
        while (true) {
            val current = items.load()
            if (items.compareAndSet(current, current + item)) return
        }
    }
}
