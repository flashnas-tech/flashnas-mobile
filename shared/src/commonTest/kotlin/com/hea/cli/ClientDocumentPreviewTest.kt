package com.hea.cli
import com.hea.cli.mobile.client.ClientDocumentPreview
import kotlin.test.*
class ClientDocumentPreviewTest {
 @Test fun markdownFormatsHeadingAndParagraph() {
  val html=ClientDocumentPreview.render("a.md","# UI Validation\n\nMarkdown fixture.".encodeToByteArray())
  assertTrue(Regex("<h1[^>]*>UI Validation</h1>").containsMatchIn(html))
  assertTrue(html.contains("<p>Markdown fixture.</p>"))
  assertFalse(html.contains("# UI Validation"))
 }
 @Test fun textIsEscapedAndHtmlCannotExecute() {
  val raw="<script>alert(1)</script>"
  assertTrue(ClientDocumentPreview.render("a.txt",raw.encodeToByteArray()).contains("&lt;script&gt;"))
  val html=ClientDocumentPreview.render("a.md",raw.encodeToByteArray())
  assertFalse(html.contains(raw));assertTrue(html.contains("default-src 'none'"))
 }
 @Test fun inputLimitAndClassification() {
  assertTrue(ClientDocumentPreview.supports("README.MD"));assertFalse(ClientDocumentPreview.supports("a.docx"))
  assertFails {ClientDocumentPreview.render("a.txt",ByteArray(ClientDocumentPreview.maxBytes+1))}
 }
}
