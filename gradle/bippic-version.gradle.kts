// One version for the phone app and the home server (see VERSION and CHANGELOG.md).
//   versionName = VERSION (MAJOR.MINOR.PATCH)
//   versionCode = number of commits: goes up with every commit. CI checks out the full history.
val bipVersion = rootProject.file("VERSION").readText().trim()
require(Regex("""\d+\.\d+\.\d+""").matches(bipVersion)) { "VERSION must be MAJOR.MINOR.PATCH, got '$bipVersion'" }
val bipBuild: Int = runCatching {
    val p = ProcessBuilder("git", "rev-list", "--count", "HEAD").directory(rootDir).redirectErrorStream(true).start()
    p.inputStream.bufferedReader().readText().trim().toInt().also { p.waitFor() }
}.getOrElse { System.getenv("BIPPIC_BUILD")?.toIntOrNull() ?: 1 }
extra["bipVersion"] = bipVersion
extra["bipBuild"] = bipBuild
