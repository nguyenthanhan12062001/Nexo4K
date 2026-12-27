import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class MiniJsonParser(private val src: String) {
  private var pos = 0

  fun parse(): Any? {
    skipWs()
    val value = parseValue()
    skipWs()
    if (pos != src.length) fail("Unexpected trailing character '${src[pos]}'")
    return value
  }

  private fun parseValue(): Any? {
    skipWs()
    if (pos >= src.length) fail("Unexpected end of JSON")
    return when (src[pos]) {
      '{' -> parseObject()
      '[' -> parseArray()
      '"' -> parseString()
      't' -> parseLiteral("true", true)
      'f' -> parseLiteral("false", false)
      'n' -> parseLiteral("null", null)
      '-', in '0'..'9' -> parseNumber()
      else -> fail("Unexpected token '${src[pos]}'")
    }
  }

  private fun parseObject(): Map<String, Any?> {
    expect('{')
    val map = LinkedHashMap<String, Any?>()
    skipWs()
    if (peek('}')) { pos++; return map }
    while (true) {
      skipWs()
      if (!peek('"')) fail("Expected object key string")
      val key = parseString()
      if (map.containsKey(key)) fail("Duplicate JSON key '$key'")
      skipWs()
      expect(':')
      map[key] = parseValue()
      skipWs()
      if (peek('}')) { pos++; return map }
      expect(',')
    }
  }

  private fun parseArray(): List<Any?> {
    expect('[')
    val list = ArrayList<Any?>()
    skipWs()
    if (peek(']')) { pos++; return list }
    while (true) {
      list.add(parseValue())
      skipWs()
      if (peek(']')) { pos++; return list }
      expect(',')
    }
  }

  private fun parseString(): String {
    expect('"')
    val sb = StringBuilder()
    while (pos < src.length) {
      val ch = src[pos++]
      when (ch) {
        '"' -> return sb.toString()
        '\\' -> {
          if (pos >= src.length) fail("Unterminated escape sequence")
          when (val esc = src[pos++]) {
            '"', '\\', '/' -> sb.append(esc)
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            'u' -> {
              if (pos + 4 > src.length) fail("Invalid unicode escape")
              val hex = src.substring(pos, pos + 4)
              sb.append(hex.toInt(16).toChar())
              pos += 4
            }
            else -> fail("Unknown escape '\\$esc'")
          }
        }
        else -> {
          if (ch.code < 0x20) fail("Unescaped control character in string")
          sb.append(ch)
        }
      }
    }
    fail("Unterminated string literal")
  }

  private fun parseNumber(): Number {
    val start = pos
    if (peek('-')) pos++
    if (pos >= src.length || !src[pos].isDigit()) fail("Invalid number")
    if (src[pos] == '0') pos++ else while (pos < src.length && src[pos].isDigit()) pos++
    var isFloat = false
    if (peek('.')) {
      isFloat = true
      pos++
      if (pos >= src.length || !src[pos].isDigit()) fail("Invalid fraction")
      while (pos < src.length && src[pos].isDigit()) pos++
    }
    if (peek('e') || peek('E')) {
      isFloat = true
      pos++
      if (peek('+') || peek('-')) pos++
      if (pos >= src.length || !src[pos].isDigit()) fail("Invalid exponent")
      while (pos < src.length && src[pos].isDigit()) pos++
    }
    val raw = src.substring(start, pos)
    return if (isFloat) raw.toDouble() else raw.toLong()
  }

  private fun <T> parseLiteral(literal: String, value: T): T {
    if (!src.startsWith(literal, pos)) fail("Expected '$literal'")
    pos += literal.length
    return value
  }

  private fun skipWs() {
    while (pos < src.length && (src[pos] == ' ' || src[pos] == '\n' || src[pos] == '\r' || src[pos] == '\t')) pos++
  }

  private fun peek(c: Char): Boolean = pos < src.length && src[pos] == c

  private fun expect(c: Char) {
    if (!peek(c)) fail("Expected '$c'")
    pos++
  }

  private fun fail(message: String): Nothing {
    throw GradleException("version.json parse error at offset $pos: $message")
  }
}

data class NexoChannelState(
  val name: String,
  val latestVersionName: String?,
  val latestVersionCode: Int?,
  val minSupportedVersionCode: Int,
  val status: String,
  val updatePolicy: String,
)

data class NexoReleaseEntry(
  val versionName: String,
  val versionCode: Int,
  val channel: String,
  val tag: String,
  val status: String,
  val commit: String?,
  val releaseDate: String,
  val minSupportedVersionCode: Int,
  val updateRequired: Boolean,
  val notesVi: List<String>,
  val notesEn: List<String>,
)

data class NexoVersionManifest(
  val schemaVersion: Int,
  val appId: String,
  val stable: NexoChannelState,
  val beta: NexoChannelState,
  val releases: List<NexoReleaseEntry>,
)

fun parseNexoVersionManifest(rawJson: String): NexoVersionManifest {
  @Suppress("UNCHECKED_CAST")
  val root = MiniJsonParser(rawJson).parse() as? Map<String, Any?>
    ?: throw GradleException("version.json root must be a JSON object")

  fun reqString(obj: Map<String, Any?>, key: String, ctx: String): String =
    obj[key] as? String ?: throw GradleException("$ctx.$key must be a string")

  fun optString(obj: Map<String, Any?>, key: String, ctx: String): String? {
    val v = obj[key] ?: return null
    return v as? String ?: throw GradleException("$ctx.$key must be a string or null")
  }

  fun reqInt(obj: Map<String, Any?>, key: String, ctx: String): Int {
    val v = obj[key] as? Long ?: throw GradleException("$ctx.$key must be an integer")
    if (v < Int.MIN_VALUE || v > Int.MAX_VALUE) throw GradleException("$ctx.$key out of Int range")
    return v.toInt()
  }

  fun optInt(obj: Map<String, Any?>, key: String, ctx: String): Int? {
    val v = obj[key] ?: return null
    val l = v as? Long ?: throw GradleException("$ctx.$key must be an integer or null")
    if (l < Int.MIN_VALUE || l > Int.MAX_VALUE) throw GradleException("$ctx.$key out of Int range")
    return l.toInt()
  }

  fun reqBool(obj: Map<String, Any?>, key: String, ctx: String): Boolean =
    obj[key] as? Boolean ?: throw GradleException("$ctx.$key must be a boolean")

  fun reqStringList(obj: Map<String, Any?>, key: String, ctx: String): List<String> {
    val arr = obj[key] as? List<Any?> ?: throw GradleException("$ctx.$key must be an array")
    return arr.mapIndexed { idx, item ->
      item as? String ?: throw GradleException("$ctx.$key[$idx] must be a string")
    }
  }

  @Suppress("UNCHECKED_CAST")
  fun parseChannel(name: String, raw: Any?): NexoChannelState {
    val obj = raw as? Map<String, Any?> ?: throw GradleException("channels.$name must be an object")
    return NexoChannelState(
      name = name,
      latestVersionName = optString(obj, "latestVersionName", "channels.$name"),
      latestVersionCode = optInt(obj, "latestVersionCode", "channels.$name"),
      minSupportedVersionCode = reqInt(obj, "minSupportedVersionCode", "channels.$name"),
      status = reqString(obj, "status", "channels.$name"),
      updatePolicy = reqString(obj, "updatePolicy", "channels.$name"),
    )
  }

  @Suppress("UNCHECKED_CAST")
  val channelsObj = root["channels"] as? Map<String, Any?>
    ?: throw GradleException("version.json missing 'channels' object")
  val releasesArr = root["releases"] as? List<Any?>
    ?: throw GradleException("version.json missing 'releases' array")

  val releases = releasesArr.mapIndexed { idx, item ->
    @Suppress("UNCHECKED_CAST")
    val obj = item as? Map<String, Any?> ?: throw GradleException("releases[$idx] must be an object")
    @Suppress("UNCHECKED_CAST")
    val notesObj = obj["releaseNotes"] as? Map<String, Any?>
      ?: throw GradleException("releases[$idx].releaseNotes must be an object")
    NexoReleaseEntry(
      versionName = reqString(obj, "versionName", "releases[$idx]"),
      versionCode = reqInt(obj, "versionCode", "releases[$idx]"),
      channel = reqString(obj, "channel", "releases[$idx]"),
      tag = reqString(obj, "tag", "releases[$idx]"),
      status = reqString(obj, "status", "releases[$idx]"),
      commit = optString(obj, "commit", "releases[$idx]"),
      releaseDate = reqString(obj, "releaseDate", "releases[$idx]"),
      minSupportedVersionCode = reqInt(obj, "minSupportedVersionCode", "releases[$idx]"),
      updateRequired = reqBool(obj, "updateRequired", "releases[$idx]"),
      notesVi = reqStringList(notesObj, "vi", "releases[$idx].releaseNotes"),
      notesEn = reqStringList(notesObj, "en", "releases[$idx].releaseNotes"),
    )
  }

  return NexoVersionManifest(
    schemaVersion = reqInt(root, "schemaVersion", "root"),
    appId = reqString(root, "appId", "root"),
    stable = parseChannel("stable", channelsObj["stable"]),
    beta = parseChannel("beta", channelsObj["beta"]),
    releases = releases,
  )
}

fun runGitCommand(repoRoot: File, vararg args: String): Pair<Int, String> {
  val pb = ProcessBuilder(listOf("git") + args)
    .directory(repoRoot)
    .redirectErrorStream(true)
  val proc = pb.start()
  val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
  val code = proc.waitFor()
  return code to output
}

abstract class ValidateAppVersionTask : DefaultTask() {
  @get:InputFile
  abstract val versionFile: RegularFileProperty

  @get:Input
  abstract val requestedChannel: Property<String>

  @get:Input
  abstract val verifyGitHistoryForced: Property<Boolean>

  @get:Input
  abstract val verifyTagNotExists: Property<Boolean>

  @get:Input
  abstract val ciEnvironment: Property<Boolean>

  @get:Input
  abstract val repoRootPath: Property<String>

  @TaskAction
  fun validate() {
    val errors = mutableListOf<String>()
    val manifest = parseNexoVersionManifest(versionFile.get().asFile.readText(Charsets.UTF_8))

    if (manifest.schemaVersion != 1) {
      errors += "Unsupported schemaVersion=${manifest.schemaVersion} (expected 1)."
    }
    if (manifest.appId != "com.nexo.ai4k") {
      errors += "appId mismatch: '${manifest.appId}' (expected 'com.nexo.ai4k')."
    }
    if (manifest.releases.isEmpty()) {
      errors += "releases[] must not be empty."
    }

    val stableRegex = Regex("^[0-9]+\\.[0-9]\\.[0-9]$")
    val betaRegex = Regex("^[0-9]+\\.[0-9]\\.[0-9]-beta\\.[1-9][0-9]*$")
    val dateRegex = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    val shaRegex = Regex("^[0-9a-f]{7,40}$")

    fun parseVersionTuple(versionName: String): List<Int>? {
      val parts = versionName.split("-beta.")
      val xyz = parts[0].split(".")
      if (xyz.size != 3) return null
      val x = xyz[0].toIntOrNull() ?: return null
      val y = xyz[1].toIntOrNull() ?: return null
      val z = xyz[2].toIntOrNull() ?: return null
      if (y !in 0..9 || z !in 0..9) return null
      val betaNum = if (parts.size == 2) (parts[1].toIntOrNull() ?: return null) else Int.MAX_VALUE
      return listOf(x, y, z, betaNum)
    }

    fun compareVersionTuples(a: List<Int>, b: List<Int>): Int {
      for (i in 0 until 4) {
        if (a[i] != b[i]) return a[i].compareTo(b[i])
      }
      return 0
    }

    val seenCodes = mutableMapOf<Int, String>()
    val seenNames = mutableSetOf<String>()
    val seenTags = mutableSetOf<String>()
    var maxReleasedCode = 0

    for (entry in manifest.releases) {
      val ctx = "${entry.versionName} (code=${entry.versionCode})"
      if (entry.versionCode <= 0) errors += "$ctx: versionCode must be >= 1."
      if (entry.minSupportedVersionCode <= 0) errors += "$ctx: minSupportedVersionCode must be >= 1."
      if (entry.minSupportedVersionCode > entry.versionCode) {
        errors += "$ctx: minSupportedVersionCode (${entry.minSupportedVersionCode}) > versionCode (${entry.versionCode})."
      }
      when (entry.channel) {
        "stable" -> if (!stableRegex.matches(entry.versionName)) {
          errors += "$ctx: Stable versionName must match X.Y.Z with Y and Z in 0..9 (overflow carries over, e.g. 1.0.9 -> 1.1.0, 1.9.0 -> 2.0.0)."
        }
        "beta" -> if (!betaRegex.matches(entry.versionName)) {
          errors += "$ctx: Beta versionName must match X.Y.Z-beta.N with Y and Z in 0..9 and N >= 1."
        }
        else -> errors += "$ctx: invalid channel '${entry.channel}'."
      }
      if (entry.tag.startsWith("wf-v")) errors += "$ctx: tag '${entry.tag}' uses reserved workflow prefix 'wf-v'."
      if (entry.tag != "v${entry.versionName}") errors += "$ctx: tag '${entry.tag}' must equal 'v${entry.versionName}'."
      if (entry.status != "draft" && entry.status != "released") errors += "$ctx: invalid status '${entry.status}'."
      if (!dateRegex.matches(entry.releaseDate)) errors += "$ctx: releaseDate '${entry.releaseDate}' must be YYYY-MM-DD."
      if (entry.commit != null && !shaRegex.matches(entry.commit)) errors += "$ctx: commit '${entry.commit}' must be a lowercase hex SHA."
      if (entry.notesVi.isEmpty() || entry.notesVi.any { it.isBlank() }) errors += "$ctx: releaseNotes.vi must not be empty."
      if (entry.notesEn.isEmpty() || entry.notesEn.any { it.isBlank() }) errors += "$ctx: releaseNotes.en must not be empty."

      val existingNameForCode = seenCodes.putIfAbsent(entry.versionCode, entry.versionName)
      if (existingNameForCode != null) {
        errors += "Duplicate versionCode ${entry.versionCode} reused by '$existingNameForCode' and '${entry.versionName}'."
      }
      if (!seenNames.add(entry.versionName)) errors += "Duplicate versionName '${entry.versionName}'."
      if (!seenTags.add(entry.tag)) errors += "Duplicate tag '${entry.tag}'."
      if (entry.status == "released" && entry.versionCode > maxReleasedCode) maxReleasedCode = entry.versionCode
    }

    val activeDraftCodes = listOf(manifest.stable, manifest.beta)
      .mapNotNull { it.latestVersionCode }
      .toSet()
    for (entry in manifest.releases.filter { it.status == "draft" && it.versionCode in activeDraftCodes }) {
      if (maxReleasedCode > 0 && entry.versionCode <= maxReleasedCode) {
        errors += "Draft '${entry.versionName}' has versionCode ${entry.versionCode} <= highest released versionCode $maxReleasedCode."
      }
    }

    fun checkChannel(ch: NexoChannelState) {
      val chReleases = manifest.releases.filter { it.channel == ch.name }
      if (chReleases.isEmpty()) {
        if (ch.status != "empty" || ch.latestVersionName != null || ch.latestVersionCode != null) {
          errors += "Channel '${ch.name}' has no releases so status must be 'empty' and latest pointers must be null."
        }
        return
      }
      val ordered = chReleases.sortedBy { it.versionCode }
      for (i in 1 until ordered.size) {
        val prev = ordered[i - 1]
        val cur = ordered[i]
        val prevTuple = parseVersionTuple(prev.versionName)
        val curTuple = parseVersionTuple(cur.versionName)
        if (prevTuple != null && curTuple != null && compareVersionTuples(curTuple, prevTuple) <= 0) {
          errors += "Channel '${ch.name}' version regression: '${cur.versionName}' (code=${cur.versionCode}) must be > '${prev.versionName}' (code=${prev.versionCode})."
        }
      }
      val highest = ordered.last()
      if (ch.status == "empty") errors += "Channel '${ch.name}' has releases so status cannot be 'empty'."
      if (ch.latestVersionName != highest.versionName || ch.latestVersionCode != highest.versionCode) {
        errors += "Channel '${ch.name}' latest pointer (${ch.latestVersionName}/${ch.latestVersionCode}) must match highest ${ch.name} release (${highest.versionName}/${highest.versionCode})."
      }
      if (ch.minSupportedVersionCode > highest.versionCode) {
        errors += "Channel '${ch.name}' minSupportedVersionCode (${ch.minSupportedVersionCode}) > latestVersionCode (${highest.versionCode})."
      }
    }
    checkChannel(manifest.stable)
    checkChannel(manifest.beta)

    val reqCh = requestedChannel.get()
    val reqState = if (reqCh == "beta") manifest.beta else manifest.stable
    if (reqState.latestVersionName == null || reqState.latestVersionCode == null) {
      errors += "Requested channel '$reqCh' has no configured release entry in version.json."
    }

    val repoRoot = File(repoRootPath.get())
    val strictGit = verifyGitHistoryForced.get() || ciEnvironment.get()
    val (gitCheckCode, gitCheckOut) = runGitCommand(repoRoot, "rev-parse", "--is-inside-work-tree")
    val inGitRepo = gitCheckCode == 0 && gitCheckOut == "true"

    if (!inGitRepo) {
      if (strictGit) {
        errors += "Git repository is required for strict version validation (not inside a Git working tree)."
      } else {
        logger.warn("[validateAppVersion] Not a Git repository — skipping Git history/tag checks (enforced automatically in Git repos & CI).")
      }
    } else {
      val (shallowCode, shallowOut) = runGitCommand(repoRoot, "rev-parse", "--is-shallow-repository")
      if (shallowCode == 0 && shallowOut == "true" && strictGit) {
        errors += "Incomplete (shallow) Git history detected. Run checkout with fetch-depth: 0."
      } else if (shallowCode == 0 && shallowOut == "true") {
        logger.warn("[validateAppVersion] Shallow Git history detected; historical version checks may be incomplete.")
      }

      val (tagListCode, tagListOut) = runGitCommand(repoRoot, "tag", "--list")
      val existingTags = if (tagListCode == 0 && tagListOut.isNotBlank()) {
        tagListOut.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
      } else {
        emptySet()
      }

      if (verifyTagNotExists.get() && reqState.latestVersionName != null) {
        val targetTag = "v${reqState.latestVersionName}"
        if (existingTags.contains(targetTag)) {
          errors += "Target release tag '$targetTag' already exists in Git. Refusing duplicate release."
        }
      }

      val currentByName = manifest.releases.associateBy { it.versionName }
      val (logCode, logOut) = runGitCommand(repoRoot, "log", "--format=%H", "--", "version.json")
      val histCommits = if (logCode == 0 && logOut.isNotBlank()) {
        logOut.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
      } else {
        emptyList()
      }

      val releasedHistoryByName = mutableMapOf<String, NexoReleaseEntry>()
      val releasedHistoryByCode = mutableMapOf<Int, String>()
      var maxEverIssuedCode = 0

      for (sha in histCommits) {
        val (showCode, showOut) = runGitCommand(repoRoot, "show", "$sha:version.json")
        if (showCode != 0 || showOut.isBlank()) continue
        val histManifest = try { parseNexoVersionManifest(showOut) } catch (_: Exception) { continue }
        for (h in histManifest.releases) {
          if (h.versionCode > maxEverIssuedCode) maxEverIssuedCode = h.versionCode
          val isImmutable = h.status == "released" || existingTags.contains(h.tag)
          if (isImmutable) {
            releasedHistoryByName.putIfAbsent(h.versionName, h)
            val prevName = releasedHistoryByCode.putIfAbsent(h.versionCode, h.versionName)
            if (prevName != null && prevName != h.versionName) {
              errors += "Git history corruption: versionCode ${h.versionCode} was assigned to both '$prevName' and '${h.versionName}'."
            }
          }
        }
      }

      val currentMaxCode = manifest.releases.maxOfOrNull { it.versionCode } ?: 0
      if (maxEverIssuedCode > 0 && currentMaxCode < maxEverIssuedCode) {
        errors += "versionCode regression: current max versionCode ($currentMaxCode) is lower than max ever issued in Git history ($maxEverIssuedCode)."
      }

      for ((histName, histEntry) in releasedHistoryByName) {
        val cur = currentByName[histName]
        if (cur == null) {
          errors += "Released version '$histName' (code=${histEntry.versionCode}) was removed from version.json."
          continue
        }
        if (cur.versionCode != histEntry.versionCode) {
          errors += "Released version '$histName' changed versionCode from ${histEntry.versionCode} to ${cur.versionCode}."
        }
        if (cur.channel != histEntry.channel) {
          errors += "Released version '$histName' changed channel from '${histEntry.channel}' to '${cur.channel}'."
        }
        if (cur.tag != histEntry.tag) {
          errors += "Released version '$histName' changed tag from '${histEntry.tag}' to '${cur.tag}'."
        }
        if (cur.status != "released" && existingTags.contains(cur.tag)) {
          errors += "Version '$histName' already has Git tag '${cur.tag}' so its status must be 'released'."
        }
      }

      for (cur in manifest.releases) {
        val prevNameForCode = releasedHistoryByCode[cur.versionCode]
        if (prevNameForCode != null && prevNameForCode != cur.versionName) {
          errors += "versionCode ${cur.versionCode} was already issued to released version '$prevNameForCode' and cannot be reused for '${cur.versionName}'."
        }
      }

      for (cur in manifest.releases.filter { it.status == "released" }) {
        if (!existingTags.contains(cur.tag)) {
          errors += "Released version '${cur.versionName}' requires existing Git tag '${cur.tag}'."
          continue
        }
        val (peelCode, peeledSha) = runGitCommand(repoRoot, "rev-list", "-n", "1", cur.tag)
        if (peelCode != 0 || peeledSha.isBlank()) {
          errors += "Could not resolve commit for tag '${cur.tag}'."
          continue
        }
        if (cur.commit != null && !peeledSha.startsWith(cur.commit)) {
          errors += "Tag '${cur.tag}' points to commit $peeledSha, which does not match version.json commit '${cur.commit}'."
        }
        val (tagJsonCode, tagJsonOut) = runGitCommand(repoRoot, "show", "${cur.tag}:version.json")
        if (tagJsonCode == 0 && tagJsonOut.isNotBlank()) {
          val tagManifest = try { parseNexoVersionManifest(tagJsonOut) } catch (_: Exception) { null }
          val tagEntry = tagManifest?.releases?.firstOrNull { it.versionName == cur.versionName }
          if (tagEntry == null) {
            errors += "Tagged commit ${cur.tag} does not contain version entry '${cur.versionName}' in version.json."
          } else if (tagEntry.versionCode != cur.versionCode || tagEntry.channel != cur.channel || tagEntry.tag != cur.tag) {
            errors += "Identity mismatch for '${cur.versionName}' against tag '${cur.tag}'."
          }
        }
      }

      val appTagNames = manifest.releases.map { it.tag }.toSet()
      for (t in existingTags) {
        if (t.startsWith("wf-v") && appTagNames.contains(t.removePrefix("wf-"))) {
          errors += "Tag namespace collision detected between workflow tag '$t' and app tag '${t.removePrefix("wf-")}'."
        }
      }
    }

    if (errors.isNotEmpty()) {
      val report = errors.joinToString(separator = "\n") { "  - $it" }
      throw GradleException("App version validation FAILED (${errors.size} issue(s)):\n$report")
    }

    logger.lifecycle(
      "[validateAppVersion] OK — channel=$reqCh, active=${reqState.latestVersionName} (code=${reqState.latestVersionCode}), " +
        "minSupported=${reqState.minSupportedVersionCode}, totalReleases=${manifest.releases.size}"
    )
  }
}

abstract class GenerateChangelogTask : DefaultTask() {
  @get:InputFile
  abstract val versionFile: RegularFileProperty

  @get:Input
  abstract val repoRootPath: Property<String>

  @get:OutputFile
  abstract val combinedOut: RegularFileProperty

  @get:OutputFile
  abstract val stableOut: RegularFileProperty

  @get:OutputFile
  abstract val betaOut: RegularFileProperty

  @TaskAction
  fun generate() {
    val manifest = parseNexoVersionManifest(versionFile.get().asFile.readText(Charsets.UTF_8))
    val repoRoot = File(repoRootPath.get())
    val inGit = runGitCommand(repoRoot, "rev-parse", "--is-inside-work-tree").let { it.first == 0 && it.second == "true" }

    fun enrichReleaseDateAndSha(entry: NexoReleaseEntry): Pair<String, String> {
      if (!inGit) return entry.releaseDate to (entry.commit ?: "untagged")
      val (peelCode, sha) = runGitCommand(repoRoot, "rev-list", "-n", "1", entry.tag)
      if (peelCode != 0 || sha.isBlank()) return entry.releaseDate to (entry.commit ?: "untagged")
      val (dateCode, gitDate) = runGitCommand(repoRoot, "log", "-1", "--format=%cs", sha)
      val date = if (dateCode == 0 && gitDate.isNotBlank()) gitDate else entry.releaseDate
      return date to sha.take(8)
    }

    fun renderChannelEntries(entries: List<NexoReleaseEntry>, emptyMessage: String): String {
      if (entries.isEmpty()) return "$emptyMessage\n"
      return entries.sortedByDescending { it.versionCode }.joinToString(separator = "\n") { entry ->
        val (date, shortSha) = enrichReleaseDateAndSha(entry)
        val badge = if (entry.status == "released") "released" else "draft"
        buildString {
          appendLine("## ${entry.versionName} (code ${entry.versionCode}) — ${entry.channel.uppercase()} [$badge]")
          appendLine("- **Ngày phát hành:** $date · **Tag:** `${entry.tag}` · **Commit:** `$shortSha` · **Min supported code:** ${entry.minSupportedVersionCode}")
          appendLine()
          appendLine("### Tiếng Việt")
          entry.notesVi.forEach { appendLine("- $it") }
          appendLine()
          appendLine("### English")
          entry.notesEn.forEach { appendLine("- $it") }
          appendLine()
        }
      }
    }

    val stableEntries = manifest.releases.filter { it.channel == "stable" }
    val betaEntries = manifest.releases.filter { it.channel == "beta" }

    stableOut.get().asFile.apply {
      parentFile.mkdirs()
      writeText(
        "# Changelog — Nexo4K (Stable)\n\n" +
          "> Chỉ chứa các bản phát hành kênh **Stable**. Nguồn: `version.json` + Git tags.\n\n" +
          renderChannelEntries(stableEntries, "_Chưa có bản phát hành Stable._"),
        Charsets.UTF_8,
      )
    }

    betaOut.get().asFile.apply {
      parentFile.mkdirs()
      writeText(
        "# Changelog — Nexo4K (Beta)\n\n" +
          "> Chỉ chứa các bản thử nghiệm kênh **Beta**. Không trộn vào Stable.\n\n" +
          renderChannelEntries(betaEntries, "_Chưa có bản phát hành Beta nào._"),
        Charsets.UTF_8,
      )
    }

    val nowUtc = DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC))
    combinedOut.get().asFile.apply {
      parentFile.mkdirs()
      writeText(
        "# Changelog — Nexo4K\n\n" +
          "> Tự động sinh bởi `./gradlew generateChangelog` từ `version.json` và lịch sử Git (`$nowUtc`).\n" +
          "> Stable và Beta được tách biệt hoàn toàn.\n\n" +
          "---\n\n" +
          "# Kênh Stable\n\n" +
          renderChannelEntries(stableEntries, "_Chưa có bản phát hành Stable._") +
          "\n---\n\n" +
          "# Kênh Beta\n\n" +
          renderChannelEntries(betaEntries, "_Chưa có bản phát hành Beta nào._"),
        Charsets.UTF_8,
      )
    }
    logger.lifecycle("[generateChangelog] Wrote docs/CHANGELOG.md, docs/CHANGELOG_STABLE.md, docs/CHANGELOG_BETA.md")
  }
}

abstract class PrintVersionInfoTask : DefaultTask() {
  @get:InputFile
  abstract val versionFile: RegularFileProperty

  @get:Input
  abstract val requestedChannel: Property<String>

  @TaskAction
  fun printInfo() {
    val manifest = parseNexoVersionManifest(versionFile.get().asFile.readText(Charsets.UTF_8))
    val ch = requestedChannel.get()
    val state = if (ch == "beta") manifest.beta else manifest.stable
    val entry = manifest.releases.firstOrNull {
      it.channel == ch && it.versionName == state.latestVersionName && it.versionCode == state.latestVersionCode
    }
    fun q(v: String?): String = if (v == null) "null" else "\"${v.replace("\\", "\\\\").replace("\"", "\\\"")}\""
    println(
      """
      {
        "appId": ${q(manifest.appId)},
        "channel": ${q(ch)},
        "versionName": ${q(entry?.versionName)},
        "versionCode": ${entry?.versionCode ?: "null"},
        "minSupportedVersionCode": ${state.minSupportedVersionCode},
        "tag": ${q(entry?.tag)},
        "status": ${q(entry?.status)},
        "stableLatestVersionName": ${q(manifest.stable.latestVersionName)},
        "stableLatestVersionCode": ${manifest.stable.latestVersionCode ?: "null"},
        "betaLatestVersionName": ${q(manifest.beta.latestVersionName)},
        "betaLatestVersionCode": ${manifest.beta.latestVersionCode ?: "null"}
      }
      """.trimIndent()
    )
  }
}
