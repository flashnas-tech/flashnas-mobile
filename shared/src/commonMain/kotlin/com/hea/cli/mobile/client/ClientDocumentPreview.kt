package com.hea.cli.mobile.client

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.commonmark.CommonMarkFlavourDescriptor
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.html.URI
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser

/** Shared read-only text document presentation. No scripts or remote assets. */
object ClientDocumentPreview {
    const val maxBytes: Int = 1024 * 1024
    fun supports(name: String): Boolean = ClientMediaRules.extension(name) in setOf("txt", "md", "markdown")
    private fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    fun render(name: String, bytes: ByteArray): String {
        require(bytes.size <= maxBytes) { "preview_unavailable" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        val content = if (ClientMediaRules.extension(name) == "txt") "<pre>${escape(text)}</pre>" else {
            val flavor = object : CommonMarkFlavourDescriptor() {
                override fun createHtmlGeneratingProviders(linkMap: LinkMap, baseURI: URI?): Map<IElementType, GeneratingProvider> {
                    val escaped = object : GeneratingProvider {
                        override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
                            visitor.consumeHtml(escape(node.getTextInNode(text).toString()))
                        }
                    }
                    return super.createHtmlGeneratingProviders(linkMap, baseURI) + mapOf(
                        MarkdownElementTypes.HTML_BLOCK to escaped, MarkdownTokenTypes.HTML_TAG to escaped)
                }
            }
            HtmlGenerator(text, MarkdownParser(flavor).buildMarkdownTreeFromString(text), flavor).generateHtml()
        }
        return """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'"><style>html{background:#fff;color:#202124;font:16px/1.55 -apple-system,Roboto,sans-serif}body{margin:16px;overflow-wrap:anywhere}h1{font-size:26px}h2{font-size:22px}h3{font-size:19px}h1,h2,h3{line-height:1.3;margin:0 0 16px}p{margin:0 0 14px}pre{white-space:pre-wrap;margin:0;font:14px/1.6 ui-monospace,monospace}code{font-family:ui-monospace,monospace;background:#f3f4f6}blockquote{margin-left:0;padding-left:12px;border-left:3px solid #ddd}a{color:inherit;text-decoration:none;pointer-events:none}img{display:none}</style></head><body>$content</body></html>"""
    }
}
