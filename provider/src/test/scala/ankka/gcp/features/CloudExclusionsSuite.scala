package ankka.gcp.features

import ankka.gcp.Sources

import java.nio.file.Files

/** What the real-cloud suite leaves out against the table that says so, title by title. */
class CloudExclusionsSuite extends munit.FunSuite:

  private val table = Files
    .readString(
      Sources.root.resolve("specs/001-fulfil-cloud-requests/contracts/nightly.md")
    )
    .linesIterator
    .map(_.split('|').map(_.trim))
    .collect {
      case Array(_, title, how, why) if how == "`ranElsewhere`" || how == "`assume`" =>
        (title.replaceAll("; (every row|row `.*`)$", ""), how, why)
    }
    .toVector

  private def rows(how: String) =
    table.collect { case (title, `how`, why) => title -> why }.toMap

  test("each scenario left out is in the table, with the same reason, and no other is") {
    assertEquals(table.size, 12)
    assertEquals(FulfilmentCloudFeatures.leftOut, rows("`ranElsewhere`"))
    assertEquals(FulfilmentCloudFeatures.rowsLeftOut, rows("`assume`"))
  }
