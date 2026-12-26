package com.guzifeng.oppowrite.zotero

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

/** Namespace-aware subset used by the Zotero RDF/XML exporter. References may precede their subjects. */
internal class RdfGraph private constructor(
    val roots: List<Node>,
    private val resources: Map<String, Node>
) {
    class Node(val key: String, val id: String, val ref: String = "") {
        val children = ArrayList<Node>(1)
        var text = ""
        fun value(vararg names: String) = children.firstOrNull { it.key in names && it.text.isNotBlank() }?.text.orEmpty()
        fun kind() = children.firstOrNull { it.key == "rdf:type" }?.ref?.substringAfterLast('#')
            ?.substringAfterLast('/')?.lowercase() ?: key.substringAfter(':')
    }

    fun pointers(node: Node, vararg names: String): List<String> = node.children.filter { it.key in names }
        .flatMap { edge ->
            when {
                edge.ref.isNotEmpty() -> listOf(edge.ref)
                edge.children.isNotEmpty() -> edge.children.map { it.id }
                edge.text.isNotEmpty() -> listOf(edge.text)
                else -> emptyList()
            }
        }

    fun values(node: Node, vararg names: String): List<Node> {
        val result = mutableListOf<Node>()
        fun expand(edge: Node, depth: Int) {
            if (depth > 8 || result.size > 10000) error("RDF 引用层级过深或出现循环")
            val target = resources[edge.ref] ?: edge
            if (target.key in containers || target.key == "rdf:li" || target.key.startsWith("rdf:_")) {
                if (target.children.isEmpty()) result.add(target)
                else target.children.forEach { expand(it, depth + 1) }
            } else result.add(target)
        }
        for (edge in node.children.filter { it.key in names }) {
            if (edge.ref.isNotEmpty() || edge.children.isEmpty()) expand(edge, 0)
            else if (edge.children.any { it.key in setOf("foaf:surname", "foaf:name", "rdf:value", "dc:title") }) {
                result.add(edge)
            } else edge.children.forEach { expand(it, 0) }
        }
        return result
    }

    companion object {
        private const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        private val containers = setOf("rdf:seq", "rdf:bag", "rdf:alt")
        private val prefixes = mapOf(
            RDF to "rdf",
            "http://purl.org/net/biblio#" to "bib",
            "http://purl.org/dc/elements/1.1/" to "dc",
            "http://purl.org/dc/terms/" to "dcterms",
            "http://prismstandard.org/namespaces/1.2/basic/" to "prism",
            "http://prismstandard.org/namespaces/basic/2.0/" to "prism",
            "http://xmlns.com/foaf/0.1/" to "foaf",
            "http://nwalsh.com/rdf/vCard#" to "vcard",
            "http://www.w3.org/2006/vcard/ns#" to "vcard",
            "http://purl.org/rss/1.0/modules/link/" to "link",
            "http://www.zotero.org/namespaces/export#" to "z",
            "https://www.zotero.org/namespaces/export#" to "z"
        )

        fun parse(input: InputStream): RdfGraph {
            val reader = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                setInput(input, null)
            }
            val stack = ArrayDeque<Node>()
            val contents = ArrayDeque<StringBuilder>()
            val targets = linkedMapOf<String, Node>()
            var root: Node? = null
            var count = 0
            var textSize = 0L
            fun attr(name: String) = reader.getAttributeValue(RDF, name)?.trim().orEmpty()
            fun key(namespace: String?, name: String) = (prefixes[namespace] ?: "other") + ":" + name.lowercase()
            while (true) {
                when (reader.nextToken()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.DOCDECL -> error("不支持带有 DTD 声明的 RDF")
                    XmlPullParser.START_TAG -> {
                        require(reader.depth <= 64 && ++count <= 600_000) { "RDF 文件过大，请分目录导出" }
                        val nodeId = attr("nodeID").takeIf { it.isNotEmpty() }?.let { "_:$it" }.orEmpty()
                        val property = reader.depth % 2 == 1
                        val id = attr("about").ifEmpty { attr("ID").takeIf { it.isNotEmpty() }?.let { "#$it" }.orEmpty() }
                            .ifEmpty { if (!property) nodeId else "" }.ifEmpty { "_auto_$count" }
                        val ref = attr("resource").ifEmpty { if (property) nodeId else "" }
                        val node = Node(key(reader.namespace, reader.name), id, ref)
                        if (stack.isEmpty()) {
                            require(node.key == "rdf:rdf" && root == null) { "请使用 Zotero RDF 导出文件" }
                            root = node
                        } else stack.last().children.add(node)
                        if (ref.isEmpty() && (!property || !id.startsWith("_auto_"))) targets[id] = node
                        for (i in 0 until reader.attributeCount) {
                            val ns = reader.getAttributeNamespace(i)
                            if (ns != RDF && ns in prefixes) {
                                node.children.add(Node(key(ns, reader.getAttributeName(i)), "").apply {
                                    text = reader.getAttributeValue(i).trim()
                                })
                            }
                        }
                        stack.add(node)
                        contents.add(StringBuilder())
                    }
                    XmlPullParser.END_TAG -> {
                        val node = stack.removeLast()
                        node.text = contents.removeLast().toString().trim()
                    }
                    XmlPullParser.ENTITY_REF, XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        val value = reader.text ?: error("RDF 包含未知实体")
                        if (contents.isNotEmpty()) {
                            textSize += value.length
                            require(textSize <= 48L * 1024 * 1024 && contents.last().length + value.length <= 8 * 1024 * 1024) {
                                "RDF 内容过大，请按目录分批导入"
                            }
                            contents.last().append(value)
                        }
                    }
                }
            }
            require(stack.isEmpty() && root != null) { "RDF 文件不完整" }
            // Zotero serializes some items inline, e.g. hasPart > z:Collection or a related book.
            // Anonymous field resources (authors, journals etc.) must never become library entries.
            val entries = linkedSetOf<Node>()
            entries.addAll(root.children)
            for (node in targets.values) {
                if (node.value("z:itemtype").isNotBlank() || node.kind() == "collection") entries.add(node)
            }
            return RdfGraph(entries.toList(), targets)
        }
    }
}
