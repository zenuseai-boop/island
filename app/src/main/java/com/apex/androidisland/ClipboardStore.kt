package com.apex.androidisland

import android.net.Uri
import java.util.concurrent.CopyOnWriteArrayList

enum class ClipType { PHOTO, TEXT, LINK }

data class ClipItem(
    val id: Long = System.nanoTime(),
    val type: ClipType,
    val content: String,
    val label: String = "",
    val imageUri: Uri? = null
)

object ClipboardStore {
    private val items = CopyOnWriteArrayList<ClipItem>().apply {
        add(ClipItem(type = ClipType.TEXT, content = "Meeting Notes: Design review at 2:00 PM"))
        add(ClipItem(type = ClipType.LINK, content = "https://t.me/design_chat"))
    }

    var selectedId: Long? = items.firstOrNull()?.id
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun all(): List<ClipItem> = items.toList()

    fun addFront(item: ClipItem) {
        if (items.firstOrNull()?.content == item.content && items.firstOrNull()?.type == item.type) return
        items.add(0, item)
        if (items.size > 12) items.removeAt(items.lastIndex)
        selectedId = item.id
        notifyAllListeners()
    }

    fun clear() {
        items.clear()
        selectedId = null
        notifyAllListeners()
    }

    fun select(id: Long) {
        selectedId = id
        notifyAllListeners()
    }

    fun selectedOrFirst(): ClipItem? = items.firstOrNull { it.id == selectedId } ?: items.firstOrNull()

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyAllListeners() {
        listeners.forEach { it.invoke() }
    }
}
