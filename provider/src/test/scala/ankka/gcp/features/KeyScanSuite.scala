package ankka.gcp.features

import java.io.ByteArrayInputStream

class KeyScanSuite extends munit.FunSuite:

  // Put together here, so that no file of the repository holds what looks like a key.
  private val header   = Vector("-----BEGIN", "PRIVATE KEY-----").mkString(" ")
  private val material = "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSj" * 2
  private val filler   = "x" * ((1 << 22) - 30)

  private def file(text: String) =
    KeyScan.holds(KeyScan.KeyFile, ByteArrayInputStream(text.getBytes))
  private def any(text: String) =
    KeyScan.holds(KeyScan.AnyKey, ByteArrayInputStream(text.getBytes))

  test("a key file is found by its kind and by its key, across the edge of a read too") {
    for text <- Vector(
        "{\"type\": \"service_" + "account\"}",
        s"""{"private_key": "$header\\n$material"}""",
        s"""$filler$header\\n$material"""
      )
    do
      assert(file(text))
      assert(any(text))
  }

  test("a PEM file is a private key, and not a key file") {
    assert(any(s"$header\n$material"))
    assert(!file(s"$header\n$material"))
  }

  test("the header by itself, as a library that reads keys has it, is neither") {
    for text <- Vector(s"$filler$header\u0000${header.reverse}", "") do
      assert(!any(text))
      assert(!file(text))
  }
