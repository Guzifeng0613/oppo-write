package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.translate.PaperTerms
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore.PageContextHint
import org.junit.Assert.*
import org.junit.Test

class LibraryCatalogTest {
    @Test fun descendantsMultipleTagsSearchAndOrderingDoNotDuplicateDocuments() {
        val a = PdfDocInfo("hash", "Methods", "a", 2, folderId = 1, otherFolders = setOf(2),
            metadata = PaperMetadata(mapOf(PaperField.AUTHOR to "Chen", PaperField.DOI to "10.1234/x"),
                listOf("AI/NLP", "AI/Vision", "Read")))
        val b = PdfDocInfo("b", "Biology", "b", 5, metadata = PaperMetadata(tags = listOf("ai/other")))
        val catalog = LibraryCatalog(LibraryData(listOf(a, b), listOf(Folder(1, 0, "My"), Folder(2, 1, "Topics")),
            emptyList(), mapOf("b" to 2), emptyList()))
        assertEquals(1, catalog.counts[1])
        assertEquals(1, catalog.counts[2])
        assertEquals(1, catalog.counts[0])
        assertEquals(2, catalog.tags["AI"])
        assertEquals(4, catalog.tags.keys.count { it.startsWith("ai", true) })
        assertEquals(listOf(a), catalog.search(-1, setOf("AI", "Read"), "chen", emptySet(), PaperOrder.RECENT))
        assertEquals(listOf(a), catalog.search(2, setOf(), "10.1234/X", emptySet(), PaperOrder.RECENT))
        assertEquals(listOf(b), catalog.search(0, setOf(), "content", setOf("hash", "b"), PaperOrder.TITLE))
        assertEquals(listOf(b, a), catalog.search(-1, setOf(), "", emptySet(), PaperOrder.NOTES))
    }

    @Test fun documentGlossaryUsesChosenFieldsAndSeparatesTopicsFromTranslations() {
        val index = PaperTerms(listOf("attention" to "自定义注意力", "cat" to "猫"))
        repeat(3) { index.accept("Attention and GPU inference. The category is big.") }
        val matched = index.suggest()
        assertEquals("自定义注意力", matched["attention"])
        assertFalse(matched.containsKey("cat"))
        assertTrue("GPU" in matched)
        val terms = PaperTerms.parse("Attention = 注意力\nattention = 注意机制\nGPU\n")
        assertEquals(terms, PaperTerms.parse(PaperTerms.format(terms)))
        val info = PdfDocInfo("one", "Signals", "doc", 1,
            metadata = PaperMetadata(mapOf(PaperField.ABSTRACT to "private abstract", PaperField.KEYWORDS to "encoding"),
                reference = PaperReference(true, false, true, terms)))
        val hint = PageContextHint(documentId = "one", abstractSnippet = "private abstract").withPaper(info)
        assertTrue(hint.reference.contains("Signals"))
        assertTrue(hint.reference.contains("GPU"))
        assertTrue(hint.reference.contains("encoding"))
        assertFalse(hint.reference.contains("private"))
        assertTrue(hint.abstractSnippet.isEmpty())
        assertEquals(mapOf("attention" to "注意机制"), hint.terms)
        assertThrows(IllegalArgumentException::class.java) { PageContextHint(documentId = "two").withPaper(info) }
        assertTrue(PageContextHint().terms.isEmpty())
    }
}
