package dev.dogetime.plugins.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import java.util.IdentityHashMap

/**
 * HTML parsing for the cheerio shim, with jsoup. JavaScript only holds numbers: each element it
 * sees gets an id here. Lives as long as one plugin run.
 */
internal class DomBridge {
    private val elements = ArrayList<Element>()
    private val ids = IdentityHashMap<Element, Int>()

    fun load(html: String): Int {
        val doc = Jsoup.parse(html)
        doc.outputSettings().prettyPrint(false)
        return idOf(doc)
    }

    /** Parses an HTML snippet (`$('<div>…</div>')`) and returns its top-level elements. */
    fun fragment(html: String): String {
        val body = Jsoup.parseBodyFragment(html).apply { outputSettings().prettyPrint(false) }.body()
        return idsJson(body.children())
    }

    /** Elements matching [selector] inside each of [contextJson]'s elements (not the elements themselves). */
    fun find(contextJson: String, selector: String): String {
        val out = LinkedHashSet<Element>()
        for (context in parse(contextJson)) {
            val found = try {
                context.select(selector)
            } catch (_: Exception) {
                Elements() // An invalid or unsupported selector matches nothing, like cheerio on most errors.
            }
            found.forEach { if (it !== context) out += it }
        }
        return idsJson(out)
    }

    fun rel(idsJson: String, kind: String, selector: String): String {
        val out = LinkedHashSet<Element>()
        for (e in parse(idsJson)) {
            when (kind) {
                "parent" -> { val p: Element? = e.parent(); if (p != null && p !is Document) out += p }
                "parents" -> e.parents().filterNot { it is Document }.forEach(out::add)
                "closest" -> {
                    var cur: Element? = e
                    while (cur != null && cur !is Document) {
                        if (matches(cur, selector)) { out += cur; break }
                        cur = cur.parent()
                    }
                }
                "children" -> e.children().forEach(out::add)
                "next" -> e.nextElementSibling()?.let(out::add)
                "prev" -> e.previousElementSibling()?.let(out::add)
                "nextAll" -> e.nextElementSiblings().forEach(out::add)
                "prevAll" -> e.previousElementSiblings().forEach(out::add)
                "siblings" -> e.siblingElements().forEach(out::add)
            }
        }
        val filtered = if (selector.isBlank() || kind == "closest") out else out.filter { matches(it, selector) }
        return idsJson(filtered)
    }

    fun text(idsJson: String): String = parse(idsJson).joinToString("") { textOf(it) }

    fun html(id: Int, outer: Boolean): String? {
        val e = elements.getOrNull(id) ?: return null
        return if (outer) e.outerHtml() else e.html()
    }

    fun attr(id: Int, name: String): String? {
        val e = elements.getOrNull(id) ?: return null
        return if (e.hasAttr(name)) e.attr(name) else null
    }

    fun attrs(id: Int): String {
        val e = elements.getOrNull(id) ?: return "{}"
        return JsonObject(e.attributes().associate { it.key to JsonPrimitive(it.value) }).toString()
    }

    fun tag(id: Int): String = elements.getOrNull(id)?.tagName()?.lowercase() ?: ""

    fun index(id: Int): Int = elements.getOrNull(id)?.elementSiblingIndex() ?: -1

    fun matchesId(id: Int, selector: String): Boolean = elements.getOrNull(id)?.let { matches(it, selector) } ?: false

    /** cheerio's `.text()`: raw text with its whitespace, and the contents of `<script>` and `<style>`. */
    private fun textOf(e: Element): String = when {
        e.tagName().equals("script", true) || e.tagName().equals("style", true) -> e.data()
        else -> buildString { appendText(e, this) }
    }

    private fun appendText(e: Element, out: StringBuilder) {
        for (node in e.childNodes()) {
            when (node) {
                is org.jsoup.nodes.TextNode -> out.append(node.wholeText)
                is org.jsoup.nodes.DataNode -> out.append(node.wholeData)
                is Element -> appendText(node, out)
            }
        }
    }

    private fun matches(e: Element, selector: String): Boolean = try {
        e.`is`(selector)
    } catch (_: Exception) {
        false
    }

    private fun idOf(e: Element): Int = ids.getOrPut(e) { elements.add(e); elements.size - 1 }

    private fun idsJson(list: Iterable<Element>): String = list.joinToString(",", "[", "]") { idOf(it).toString() }

    private fun parse(json: String): List<Element> =
        Json.parseToJsonElement(json).jsonArray.mapNotNull { elements.getOrNull(it.jsonPrimitive.int) }
}
