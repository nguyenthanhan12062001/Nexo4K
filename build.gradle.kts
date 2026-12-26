// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.secrets) apply false
  alias(libs.plugins.google.services) apply false
}

// Single source of truth for app versioning: /version.json
val requestedChannel = providers.gradleProperty("releaseChannel").orElse("stable").get().lowercase()
if (requestedChannel != "stable" && requestedChannel != "beta") {
  throw GradleException("Invalid -PreleaseChannel='$requestedChannel'. Expected 'stable' or 'beta'.")
}

val versionJsonText = providers.fileContents(layout.projectDirectory.file("version.json")).asText.get()
val parsedManifest = parseNexoVersionManifest(versionJsonText)
val selectedChannelState = if (requestedChannel == "beta") parsedManifest.beta else parsedManifest.stable
val activeRelease = parsedManifest.releases.firstOrNull {
  it.channel == requestedChannel &&
    it.versionName == selectedChannelState.latestVersionName &&
    it.versionCode == selectedChannelState.latestVersionCode
} ?: if (requestedChannel == "beta" && selectedChannelState.status == "empty") {
  parsedManifest.releases.first()
} else {
  throw GradleException(
    "version.json channel '$requestedChannel' pointer (${selectedChannelState.latestVersionName} / " +
      "${selectedChannelState.latestVersionCode}) does not match any release entry."
  )
}

extra["nexoAppVersionName"] = activeRelease.versionName
extra["nexoAppVersionCode"] = activeRelease.versionCode
extra["nexoReleaseChannel"] = requestedChannel
extra["nexoMinSupportedVersionCode"] = selectedChannelState.minSupportedVersionCode
extra["nexoAppTag"] = activeRelease.tag

val isCiEnv = providers.environmentVariable("CI").map { it.equals("true", ignoreCase = true) }.orElse(false)
  .zip(providers.environmentVariable("GITHUB_ACTIONS").map { it.equals("true", ignoreCase = true) }.orElse(false)) { a, b -> a || b }

val validateAppVersion = tasks.register<ValidateAppVersionTask>("validateAppVersion") {
  group = "versioning"
  description = "Validates version.json schema, Stable/Beta channel isolation, monotonicity, and Git history/tags."
  versionFile.set(layout.projectDirectory.file("version.json"))
  requestedChannel.set(providers.gradleProperty("releaseChannel").orElse("stable").map { it.lowercase() })
  verifyGitHistoryForced.set(providers.gradleProperty("verifyGitVersionHistory").map { it.equals("true", ignoreCase = true) }.orElse(false))
  verifyTagNotExists.set(providers.gradleProperty("verifyTagNotExists").map { it.equals("true", ignoreCase = true) }.orElse(false))
  ciEnvironment.set(isCiEnv)
  repoRootPath.set(layout.projectDirectory.asFile.absolutePath)
  outputs.upToDateWhen { false }
}

tasks.register<GenerateChangelogTask>("generateChangelog") {
  group = "versioning"
  description = "Generates channel-separated Stable and Beta changelogs from version.json and Git history."
  dependsOn(validateAppVersion)
  versionFile.set(layout.projectDirectory.file("version.json"))
  repoRootPath.set(layout.projectDirectory.asFile.absolutePath)
  combinedOut.set(layout.projectDirectory.file("docs/CHANGELOG.md"))
  stableOut.set(layout.projectDirectory.file("docs/CHANGELOG_STABLE.md"))
  betaOut.set(layout.projectDirectory.file("docs/CHANGELOG_BETA.md"))
  outputs.upToDateWhen { false }
}

tasks.register<PrintVersionInfoTask>("printVersionInfo") {
  group = "versioning"
  description = "Prints active app version metadata as JSON for GitHub Actions traceability."
  versionFile.set(layout.projectDirectory.file("version.json"))
  requestedChannel.set(providers.gradleProperty("releaseChannel").orElse("stable").map { it.lowercase() })
}
