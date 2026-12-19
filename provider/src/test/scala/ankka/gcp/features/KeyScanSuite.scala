package ankka.gcp.features

import java.io.ByteArrayInputStream

class KeyScanSuite extends munit.FunSuite:

  // Put together here, so that no file of the repository holds what looks like a key.
  private val header              = Vector("-----BEGIN", "PRIVATE KEY-----").mkString(" ")
  private val material            = "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSj" * 2
  private def found(text: String) = KeyScan.holdsKey(ByteArrayInputStream(text.getBytes))
  private val filler              = "x" * ((1 << 22) - 30)

  test("a key is found in a PEM file, in a key file's JSON, and across the edge of a read") {
    assert(found(s"$header\n$material"))
    assert(found(s"""{"private_key": "$header\\n$material"}"""))
    assert(found("{\"type\": \"service_" + "account\"}"))
    assert(found(s"$filler$header\n$material"))
  }

  test("the header by itself, as a library that reads keys has it, is no key") {
    assert(!found(s"$filler$header\u0000${header.reverse}"))
    assert(!found(""))
  }
