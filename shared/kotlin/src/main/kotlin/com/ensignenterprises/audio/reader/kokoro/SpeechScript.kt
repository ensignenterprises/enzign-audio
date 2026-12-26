package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.NarrationBlock
import com.ensignenterprises.audio.reader.NarrationPassage
import com.ensignenterprises.audio.reader.NarrationPlace

/**
 * The passages of one reading. The voice prepares them ahead of the listener, so this remembers which were heard
 * and where another voice would have to continue.
 */
internal class SpeechScript(
    private val passages: Iterator<NarrationPassage>,
    private val enter: (NarrationBlock) -> Boolean,
    private val onWord: (NarrationBlock, Int) -> Unit,
) {
    private class Entry(
        val passage: NarrationPassage,
        /** Where its text begins, counted over all passages. */
        val start: Int,
    )

    private val prepared = ArrayDeque<Entry>()
    private var length = 0
    private var entered: Entry? = null
    private var block: NarrationBlock? = null
    private var place: NarrationPlace? = null

    /** The next passage to prepare and the offset of its text. */
    @Synchronized
    fun next(): Pair<NarrationPassage, Int>? {
        if (!passages.hasNext()) return null
        val entry = Entry(passages.next(), length)
        length += entry.passage.text.length + 1
        prepared += entry
        return entry.passage to entry.start
    }

    /** Moves to a word as it is heard. Returns false when the listener wanted to stop before it. */
    @Synchronized
    fun reach(offset: Int): Boolean {
        var going = enterFirst()
        while (going && prepared.size > 1 && prepared[1].start <= offset) {
            prepared.removeFirst()
            going = enterFirst()
        }
        if (going) hear(offset)
        return going
    }

    private fun hear(offset: Int) {
        val at = prepared.first().let { it.passage.place(offset - it.start) }
        if (at.block !== block) {
            block = at.block
            enter(at.block)
        }
        place = at
        onWord(at.block, at.character)
    }

    /** Passes the passage that starts at [start], which another voice has read. */
    @Synchronized
    fun skip(start: Int) {
        while (prepared.isNotEmpty() && prepared.first().start <= start) prepared.removeFirst()
        place = null
    }

    /** Enters what is left, such as titles without words. */
    @Synchronized
    fun finish(): Boolean {
        while (prepared.isNotEmpty()) {
            if (!enterFirst()) return false
            prepared.removeFirst()
        }
        return true
    }

    /** What the listener hasn't heard yet, beginning with the word they are at. */
    fun rest(): Sequence<NarrationPassage> {
        val heard = place
        val pending = prepared.map(Entry::passage).toMutableList()
        if (heard != null && pending.isNotEmpty()) pending[0] = pending[0].from(heard)
        prepared.clear()
        return pending.asSequence() + passages.asSequence()
    }

    private fun enterFirst(): Boolean {
        val entry = prepared.first()
        if (entry === entered) return true
        entered = entry
        block = entry.passage.blocks.first()
        return enter(entry.passage.blocks.first())
    }
}
