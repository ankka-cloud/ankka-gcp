addSbtPlugin("org.scalameta"  % "sbt-scalafmt"        % "2.6.2")
addSbtPlugin("com.github.sbt" % "sbt-native-packager" % "1.13.0")
// The version comes from the git tag, never a file.
addSbtPlugin("com.github.sbt" % "sbt-dynver" % "5.2.0")
// The version as a value in code: every fulfilment says which provider wrote it.
addSbtPlugin("com.eed3si9n" % "sbt-buildinfo" % "0.14.0")
