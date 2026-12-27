package com.jmviewer.source

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Venera HtmlDocument / HtmlElement 桥接存储。
 * 设计参考 Ciallo-Reader（MIT）的 JsHtmlStore，按本项目需要精简。
 */
internal class JsHtmlStore {
    private val maxRetainedBytes = 8L * 1024 * 1024
    private var nextId = 0
    private val docs = LinkedHashMap<Int, Document>(16, 0.75f, true)
    private val elements = HashMap<Int, Element>()
    private val nodes = HashMap<Int, Node>()
    private val documentIds = java.util.IdentityHashMap<Document, Int>()
    private val handleIds = java.util.IdentityHashMap<Node, Int>()
    private val owners = HashMap<Int, Int>()
    private val sizes = HashMap<Int, Long>()

    private fun next(): Int = nextId++

    fun parse(jsKey: Int, html: String): Int {
        require(html.length <= 2 * 1024 * 1024) { "书源 HTML 超过 2M 字符" }
        dispose(jsKey)
        val doc = Jsoup.parse(html)
        val size = html.length * 2L + doc.getAllElements().size * 512L
        require(size <= maxRetainedBytes) { "书源 HTML 解析内存预算不足" }
        docs[jsKey] = doc
        documentIds[doc] = jsKey
        sizes[jsKey] = size
        while (docs.size > 8 || (docs.size > 1 && sizes.values.sum() > maxRetainedBytes)) {
            dispose(docs.keys.first())
        }
        return jsKey
    }

    fun dispose(docId: Int) {
        docs.remove(docId)?.let { documentIds.remove(it) }
        sizes.remove(docId)
        owners.filterValues { it == docId }.keys.forEach { id ->
            nodes.remove(id)?.let { handleIds.remove(it) }
            elements.remove(id)
            owners.remove(id)
        }
    }

    fun clear() {
        docs.clear(); elements.clear(); nodes.clear(); documentIds.clear()
        handleIds.clear(); owners.clear(); sizes.clear()
    }

    fun querySelector(docId: Int, query: String): Int? {
        val doc = docs[docId] ?: return null
        return doc.selectFirst(query)?.let { elementId(it) }
    }

    fun querySelectorAll(docId: Int, query: String): List<Int> {
        val doc = docs[docId] ?: return emptyList()
        return doc.select(query).map { elementId(it) }
    }

    fun getElementById(docId: Int, id: String): Int? {
        val doc = docs[docId] ?: return null
        return doc.getElementById(id)?.let { elementId(it) }
    }

    fun domQuerySelector(elemId: Int, query: String): Int? {
        val el = elements[elemId] ?: return null
        return el.selectFirst(query)?.let { elementId(it) }
    }

    fun domQuerySelectorAll(elemId: Int, query: String): List<Int> {
        val el = elements[elemId] ?: return emptyList()
        return el.select(query).map { elementId(it) }
    }

    fun getText(elemId: Int): String {
        val el = elements[elemId] ?: return ""
        val text = el.text()
        if (text.isNotBlank()) return text
        val tag = el.tagName().lowercase()
        if (tag == "script" || tag == "style") return el.data().trim()
        if (el.childNodes().isNotEmpty() && el.childNodes().all { it is org.jsoup.nodes.DataNode }) return el.data().trim()
        return ""
    }

    fun getAttributes(elemId: Int): Map<String, String> {
        val el = elements[elemId] ?: return emptyMap()
        val attrs = LinkedHashMap<String, String>()
        el.attributes().forEach { attrs[it.key] = it.value }
        return attrs
    }

    fun getChildren(elemId: Int): List<Int> =
        elements[elemId]?.children()?.map { elementId(it) } ?: emptyList()

    fun getNodes(elemId: Int): List<Int> =
        elements[elemId]?.childNodes()?.map { nodeId(it) } ?: emptyList()

    fun getInnerHTML(elemId: Int): String = elements[elemId]?.html() ?: ""
    fun getParent(elemId: Int): Int? = elements[elemId]?.parent()?.let { elementId(it) }
    fun getClassNames(elemId: Int): List<String> = elements[elemId]?.classNames()?.toList() ?: emptyList()
    fun getId(elemId: Int): String? = elements[elemId]?.id()?.takeIf { it.isNotBlank() }
    fun getLocalName(elemId: Int): String = elements[elemId]?.tagName() ?: ""
    fun getPreviousSibling(elemId: Int): Int? = elements[elemId]?.previousElementSibling()?.let { elementId(it) }
    fun getNextSibling(elemId: Int): Int? = elements[elemId]?.nextElementSibling()?.let { elementId(it) }
    fun nodeText(nodeId: Int): String = nodes[nodeId]?.toString() ?: ""

    fun nodeType(nodeId: Int): String = when (nodes[nodeId]) {
        is Element -> "element"
        is TextNode -> "text"
        is Comment -> "comment"
        is Document -> "document"
        else -> "unknown"
    }

    fun nodeToElement(nodeId: Int): Int? =
        (nodes[nodeId] as? Element)?.let { elementId(it) }

    private fun elementId(el: Element): Int {
        handleIds[el]?.let { return it }
        val id = next()
        elements[id] = el
        retain(id, el)
        return id
    }

    private fun nodeId(n: Node): Int {
        handleIds[n]?.let { return it }
        if (n is Element) return elementId(n)
        val id = next()
        retain(id, n)
        return id
    }

    private fun retain(id: Int, node: Node) {
        nodes[id] = node
        handleIds[node] = id
        node.ownerDocument()?.let { documentIds[it] }?.let { owners[id] = it }
    }
}
