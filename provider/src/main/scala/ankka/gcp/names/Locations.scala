package ankka.gcp.names

/** Where a bucket is. Google Cloud says whether a name is a place; nothing here keeps a list. */
object Locations:
  /** As Cloud Storage spells and answers it. */
  def ofBucket(location: String): String = location.toUpperCase(java.util.Locale.ROOT)
