package com.guzifeng.oppowrite

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.pdf.appendAnnotations
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object ZoteroFixture {
    private val encoded get() = Uri.encode("""{"annotationKey":"CITE","color":"#2ea8e5","pageLabel":"1","position":{"pageIndex":0,"rects":[[24,692,204,712]]}}""")
    val rdf get() = """<?xml version="1.0" encoding="UTF-8"?>
    <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
       xmlns:bib="http://purl.org/net/biblio#" xmlns:dc="http://purl.org/dc/elements/1.1/"
       xmlns:dcterms="http://purl.org/dc/terms/" xmlns:link="http://purl.org/rss/1.0/modules/link/"
       xmlns:z="http://www.zotero.org/namespaces/export#" xmlns:foaf="http://xmlns.com/foaf/0.1/"
       xmlns:prism="http://prismstandard.org/namespaces/1.2/basic/" xmlns:vcard="http://nwalsh.com/rdf/vCard#">
      <z:Collection rdf:about="#collection_1">
        <dc:title>研究计划</dc:title><dcterms:hasPart rdf:resource="#collection_2"/>
        <dcterms:hasPart rdf:resource="#item_1"/>
      </z:Collection>
      <z:Collection rdf:about="#collection_2">
        <dc:title>文献阅读</dc:title><dcterms:hasPart rdf:resource="#item_1"/>
        <dcterms:hasPart rdf:resource="#item_6"/>
      </z:Collection>
      <bib:Article rdf:about="#item_1">
        <z:itemType>journalArticle</z:itemType><dc:title>Learning &amp; Memory</dc:title>
        <bib:authors><rdf:Seq><rdf:li><foaf:Person><foaf:surname>王</foaf:surname>
          <foaf:givenName>明</foaf:givenName></foaf:Person></rdf:li>
          <rdf:li rdf:nodeID="author"/></rdf:Seq></bib:authors>
        <dcterms:isPartOf rdf:resource="urn:issn:1800-0001"/>
        <dc:publisher><foaf:Organization><foaf:name>示例出版社</foaf:name>
          <vcard:adr><vcard:Address><vcard:locality>上海</vcard:locality></vcard:Address></vcard:adr>
        </foaf:Organization></dc:publisher>
        <dc:date>2026-09-02</dc:date><dc:identifier>DOI 10.1234/sample</dc:identifier>
        <dc:identifier><dcterms:URI><rdf:value>https://example.org/journal</rdf:value></dcterms:URI></dc:identifier>
        <dcterms:abstract>如何复习</dcterms:abstract><bib:pages>1–10</bib:pages><dc:language>zh</dc:language>
        <dc:subject>认知/学习</dc:subject><dc:subject><z:AutomaticTag><rdf:value>记忆</rdf:value></z:AutomaticTag></dc:subject>
        <dcterms:isReferencedBy rdf:resource="#item_2"/>
        <link:link rdf:resource="#item_3"/><link:link rdf:resource="#item_4"/>
        <dc:relation rdf:resource="#item_6"/>
      </bib:Article>
      <foaf:Person rdf:nodeID="author"><foaf:surname>North</foaf:surname><foaf:givenName>Ada</foaf:givenName></foaf:Person>
      <bib:Journal rdf:about="urn:issn:1800-0001">
        <dc:title>Journal of Learning</dc:title><prism:volume>21</prism:volume><prism:number>6</prism:number>
        <dc:identifier>ISSN 1800-0001</dc:identifier>
      </bib:Journal>
      <bib:Memo rdf:about="#item_2"><rdf:value><![CDATA[<div data-schema-version="9">
        <h2>研究摘录</h2><p><strong>研究问题</strong> 与 <i>实验</i>。</p><ul><li>结论一</li><li>结论二</li></ul>
        <p><span class="highlight" data-annotation="$encoded">“Study design”</span></p>
        <img src="files/2/chart.png"><script>blocked()</script><a href="javascript:unsafe()">引用</a></div>]]></rdf:value>
      </bib:Memo>
      <z:Attachment rdf:about="#item_3"><z:itemType>attachment</z:itemType><dc:title>全文</dc:title>
        <z:path rdf:resource="files/3/Full%20text.pdf"/><link:type>application/pdf</link:type>
      </z:Attachment>
      <z:Attachment rdf:about="#item_4">
        <z:path rdf:resource="files/4/data.csv"/><link:type>text/csv</link:type></z:Attachment>
      <rdf:Description rdf:about="#item_6">
        <rdf:type rdf:resource="http://purl.org/net/biblio#Memo"/><z:itemType>note</z:itemType>
        <rdf:value>&lt;h2&gt;独立研究笔记&lt;/h2&gt;&lt;p&gt;步骤一 &amp;amp; 步骤二&lt;/p&gt;</rdf:value>
        <dc:subject>待办</dc:subject>
      </rdf:Description>
    </rdf:RDF>"""

    fun pdf(): ByteArray = ByteArrayOutputStream().also { out ->
        PDDocument().use { pdf ->
            pdf.addPage(PDPage())
            pdf.addPage(PDPage().apply { cropBox = PDRectangle(10f, 12f, 510f, 700f); rotation = 90 })
            val marks = listOf(
                InkIndex(docHash = "test", pageIndex = 0, seqNo = 1, color = HighlightColors.palette[3],
                    quads = listOf(RectF(24f, 80f, 204f, 100f)), noteText = "嵌入批注"),
                InkIndex(docHash = "test", pageIndex = 1, seqNo = 2, color = HighlightColors.palette[6],
                    quads = listOf(RectF(100f, 40f, 230f, 70f))))
            val stroke = InkStroke(0xff334455.toInt(), 2f, mutableListOf(PointF(5f, 7f), PointF(44f, 35f)))
            pdf.appendAnnotations(marks, mapOf(1 to listOf(stroke)))
            pdf.save(out)
        }
    }.toByteArray()

    fun zip(file: File, xml: String = rdf, paper: ByteArray = pdf(), extra: Map<String, ByteArray> = emptyMap()): File {
        val image = ByteArrayOutputStream().also {
            val bitmap = Bitmap.createBitmap(160, 130, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint().apply { color = 0xff2ea8e5.toInt() }
            listOf(35, 57, 49, 89, 82, 98).forEachIndexed { n, height ->
                val x = 20f + 21 * n
                canvas.drawRect(x, 120f - height, x + 15f, 120f, paint)
            }
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in mapOf("Zotero/文献.rdf" to xml.toByteArray(),
                    "Zotero/files/3/Full text.pdf" to paper, "Zotero/files/2/chart.png" to image,
                    "Zotero/files/4/data.csv" to "example,123".toByteArray()) + extra) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}
