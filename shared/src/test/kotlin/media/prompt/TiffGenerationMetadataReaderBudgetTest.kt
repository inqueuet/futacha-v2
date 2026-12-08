package com.valoser.futacha.shared.media.prompt

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TiffGenerationMetadataReaderBudgetTest {
    /**
     * Audit MED-03: many IFD entries point at the same large slice that never decodes. The reader charges the
     * read budget before it copies or decodes a slice, so it stops after the budget, not after 4096 entries.
     */
    @Test fun undecodableRepeatedSlicesAreChargedBeforeTheyAreCopied(): Unit = runBlocking {
        val sliceSize = 64 * 1024
        val entryCount = 40
        val sliceOffset = 8 + 2 + entryCount * 12 + 4
        val data = ByteArray(sliceOffset + sliceSize) { 0xff.toByte() }
        fun put16(p: Int, v: Int) { data[p] = v.toByte(); data[p + 1] = (v shr 8).toByte() }
        fun put32(p: Int, v: Int) { put16(p, v and 0xffff); put16(p + 2, v ushr 16) }
        data[0] = 'I'.code.toByte(); data[1] = 'I'.code.toByte(); put16(2, 42); put32(4, 8)
        put16(8, entryCount)
        repeat(entryCount) { index ->
            val p = 10 + index * 12
            put16(p, 0x010f); put16(p + 2, 7); put32(p + 4, sliceSize); put32(p + 8, sliceOffset)
        }
        put32(10 + entryCount * 12, 0)

        val collector = GenerationFieldCollector()
        assertFailsWith<MetadataBudgetExceeded> {
            TiffGenerationMetadataReader().read(data, "test", collector, MetadataReadBudget())
        }
        assertEquals(emptyList(), collector.fields)
    }

    @Test fun ordinaryAsciiFieldStillReadsWithinTheBudget(): Unit = runBlocking {
        val text = "Make text".encodeToByteArray()
        val valueOffset = 8 + 2 + 12 + 4
        val data = ByteArray(valueOffset + text.size)
        fun put16(p: Int, v: Int) { data[p] = v.toByte(); data[p + 1] = (v shr 8).toByte() }
        fun put32(p: Int, v: Int) { put16(p, v and 0xffff); put16(p + 2, v ushr 16) }
        data[0] = 'I'.code.toByte(); data[1] = 'I'.code.toByte(); put16(2, 42); put32(4, 8)
        put16(8, 1)
        put16(10, 0x0110); put16(12, 2); put32(14, text.size); put32(18, valueOffset)
        text.copyInto(data, valueOffset)

        val collector = GenerationFieldCollector(preserveOnly = true)
        TiffGenerationMetadataReader().read(data, "test", collector, MetadataReadBudget(maxBytes = text.size * 2))
        assertEquals(listOf("Model" to "Make text"), collector.fields.map { it.key to it.value })
    }

    /**
     * F-6: tag 700 (XMP) was charged raw before the copy and again (nodes, text at two bytes a character) by the XMP
     * parse, so an XMP of about 85-128 KiB, read before MED-03, stopped on the budget. It is charged once now.
     */
    @Test fun aLargeXmpInTag700IsStillRead(): Unit = runBlocking {
        val prompt = "cat, " + "masterpiece ".repeat(100 * 1024 / 12) + "\nSteps: 1, Sampler: Euler, Seed: 4"
        val xmp = ("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description xmlns:p=\"urn:test\"><p:parameters>$prompt</p:parameters></rdf:Description></rdf:RDF></x:xmpmeta>").encodeToByteArray()
        val valueOffset = 8 + 2 + 12 + 4
        val data = ByteArray(valueOffset + xmp.size)
        fun put16(p: Int, v: Int) { data[p] = v.toByte(); data[p + 1] = (v shr 8).toByte() }
        fun put32(p: Int, v: Int) { put16(p, v and 0xffff); put16(p + 2, v ushr 16) }
        data[0] = 'I'.code.toByte(); data[1] = 'I'.code.toByte(); put16(2, 42); put32(4, 8)
        put16(8, 1)
        put16(10, 0x02bc); put16(12, 1); put32(14, xmp.size); put32(18, valueOffset)
        xmp.copyInto(data, valueOffset)
        assertEquals(true, xmp.size in 100 * 1024..128 * 1024)

        val collector = GenerationFieldCollector()
        TiffGenerationMetadataReader().read(data, "test", collector, MetadataReadBudget())
        assertEquals(true, collector.fields.any { it.value.contains("Steps: 1, Sampler: Euler") }, collector.fields.map { it.key }.toString())
    }

    /** F-6: the prepaid bytes only cover what the parse consumes; a second slice is charged in full. */
    @Test fun aPrepaidSliceCoversOnlyItsOwnParse(): Unit = runBlocking {
        val budget = MetadataReadBudget(maxBytes = 100)
        budget.consume(40)
        budget.withPrepaid(40) { budget.consume(70) }
        assertEquals(30, budget.remaining)
        assertFailsWith<MetadataBudgetExceeded> { budget.consume(31) }
    }
}
