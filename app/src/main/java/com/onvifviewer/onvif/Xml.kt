package com.onvifviewer.onvif

/**
 * Minimal, namespace-prefix-agnostic XML helpers. ONVIF responses here are small
 * and flat enough that matching by local element name is reliable, and it keeps
 * the client free of Android-only parser APIs (so it runs in plain JVM tests).
 */
internal object Xml {

    data class Element(val attributes: Map<String, String>, val content: String)

    private const val PREFIX = "(?:[A-Za-z_][\\w.-]*:)?"
    private val attrRegex = Regex("""([\w:.-]+)\s*=\s*"([^"]*)"""")

    /** Text of the first element with the given local name, unescaped and trimmed. */
    fun text(xml: String, localName: String): String? =
        Regex("<$PREFIX$localName(?:\\s[^>]*)?>([^<]*)</$PREFIX$localName\\s*>")
            .find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()

    /** All elements with the given local name (non-nested), including self-closing ones. */
    fun elements(xml: String, localName: String): List<Element> =
        Regex(
            "<$PREFIX$localName((?:\\s[^>]*?)?)(?:/>|>(.*?)</$PREFIX$localName\\s*>)",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(xml).map { m ->
            Element(attributes(m.groupValues[1]), m.groupValues[2])
        }.toList()

    fun attributes(raw: String): Map<String, String> =
        attrRegex.findAll(raw).associate { m ->
            m.groupValues[1].substringAfter(':') to unescape(m.groupValues[2])
        }

    fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun unescape(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}
