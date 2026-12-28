package com.neuron.ai.data.skills

import android.content.Context
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.skills.RemoteSkillSummary
import com.neuron.ai.core.skills.SkillMarkdownCodec
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

@Serializable
private data class CachedRemoteCatalog(
    val fetchedAtEpochMs: Long = 0L,
    val items: List<CachedRemoteItem> = emptyList()
)

@Serializable
private data class CachedRemoteItem(
    val id: String,
    val name: String,
    val description: String,
    val repo: String,
    val path: String,
    val rawUrl: String,
    val htmlUrl: String,
    val stars: Int? = null,
    val author: String = "",
    val tags: List<String> = emptyList()
) {
    fun toSummary() = RemoteSkillSummary(
        id = id,
        name = name,
        description = description,
        repo = repo,
        path = path,
        rawUrl = rawUrl,
        htmlUrl = htmlUrl,
        stars = stars,
        author = author.ifBlank { repo.substringBefore('/') },
        tags = tags
    )

    companion object {
        fun from(s: RemoteSkillSummary) = CachedRemoteItem(
            id = s.id,
            name = s.name,
            description = s.description,
            repo = s.repo,
            path = s.path,
            rawUrl = s.rawUrl,
            htmlUrl = s.htmlUrl,
            stars = s.stars,
            author = s.author,
            tags = s.tags
        )
    }
}

/**
 * Real GitHub Skill Discovery & Importer.
 *
 * Crawls real GitHub repositories containing `SKILL.md` files via GitHub REST API
 * (`/repos/{owner}/{repo}/git/trees/HEAD?recursive=1` + `/search/repositories`) and
 * fetches real `SKILL.md` metadata from `raw.githubusercontent.com`.
 * Zero fake/mock skill lists.
 */
class GitHubSkillsCatalog(
    context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    private val gitHubTokenProvider: suspend () -> String? = { null },
    httpClient: OkHttpClient? = null
) {
    private val appFilesDir = context.filesDir
    private val cacheFile by lazy {
        File(appFilesDir, "skills/remote_catalog_cache.json").apply {
            parentFile?.mkdirs()
        }
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val client: OkHttpClient by lazy {
        (httpClient ?: OkHttpClient()).newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** Real public GitHub skill repositories scanned for SKILL.md packages. */
    val defaultRepositories = listOf(
        "anthropics/skills",
        "vercel-labs/agent-skills",
        "trailofbits/skills"
    )

    fun loadCached(): List<RemoteSkillSummary> {
        if (!cacheFile.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<CachedRemoteCatalog>(cacheFile.readText())
                .items.map { it.toSummary() }
        }.getOrDefault(emptyList())
    }

    /**
     * Fetches real SKILL.md entries from curated GitHub skill repositories.
     * Falls back to disk cache only if previously fetched cleanly; never fabricates entries.
     */
    suspend fun fetchCatalog(forceRefresh: Boolean = false): Result<List<RemoteSkillSummary>> =
        withContext(dispatchers.io) {
            if (!forceRefresh && cacheFile.isFile) {
                val cached = runCatching {
                    json.decodeFromString<CachedRemoteCatalog>(cacheFile.readText())
                }.getOrNull()
                if (cached != null && cached.items.isNotEmpty() &&
                    System.currentTimeMillis() - cached.fetchedAtEpochMs < CACHE_TTL_MS
                ) {
                    return@withContext Result.success(cached.items.map { it.toSummary() })
                }
            }

            val token = runCatching { gitHubTokenProvider() }.getOrNull()
            val semaphore = Semaphore(6)
            val allItems = mutableListOf<RemoteSkillSummary>()
            var lastError: Throwable? = null

            for (repo in defaultRepositories) {
                val repoResult = runCatching { scanRepository(repo, token, semaphore, maxSkills = 24) }
                repoResult.onSuccess { list -> allItems += list }
                    .onFailure { lastError = it; logger.w("GitHubSkills", "Repo $repo failed: ${it.message}") }
            }

            if (allItems.isEmpty()) {
                val cached = loadCached()
                if (cached.isNotEmpty()) {
                    return@withContext Result.success(cached)
                }
                return@withContext Result.failure(
                    lastError ?: IllegalStateException("Could not fetch skills from GitHub.")
                )
            }

            val deduped = allItems.distinctBy { "${it.repo}:${it.path}" }
            saveCache(deduped)
            Result.success(deduped)
        }

    /**
     * Searches real GitHub repositories & code for matching `SKILL.md` skills.
     */
    suspend fun searchGitHub(query: String): Result<List<RemoteSkillSummary>> =
        withContext(dispatchers.io) {
            val clean = query.trim()
            if (clean.isBlank()) return@withContext fetchCatalog(forceRefresh = false)

            // If user entered `owner/repo` or a github.com URL, scan or fetch it directly!
            extractRepoSlug(clean)?.let { slug ->
                return@withContext importRepoCatalog(slug)
            }
            if (clean.startsWith("https://raw.githubusercontent.com/") || clean.contains("/blob/")) {
                return@withContext runCatching {
                    listOf(fetchSingleUrlSummary(clean))
                }
            }

            val token = runCatching { gitHubTokenProvider() }.getOrNull()
            val semaphore = Semaphore(6)

            // 1. Search GitHub repositories matching `<query> skill` or `SKILL.md`
            val encoded = URLEncoder.encode("$clean SKILL.md", "UTF-8")
            val searchUrl = "https://api.github.com/search/repositories?q=$encoded&sort=stars&order=desc&per_page=8"
            val req = newGitHubRequest(searchUrl, token)

            val repoCandidates = mutableListOf<Pair<String, Int?>>()
            runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("GitHub API returned HTTP ${resp.code}")
                    }
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    root["items"]?.jsonArray?.forEach { item ->
                        val obj = item.jsonObject
                        val fullName = obj["full_name"]?.jsonPrimitive?.content ?: return@forEach
                        val stars = obj["stargazers_count"]?.jsonPrimitive?.intOrNull
                        repoCandidates += fullName to stars
                    }
                }
            }.onFailure { err ->
                // Return cached matches if rate-limited instead of failing silently
                val cachedMatches = loadCached().filter {
                    it.name.contains(clean, ignoreCase = true) ||
                        it.description.contains(clean, ignoreCase = true) ||
                        it.tags.any { t -> t.contains(clean, ignoreCase = true) }
                }
                if (cachedMatches.isNotEmpty()) return@withContext Result.success(cachedMatches)
                return@withContext Result.failure(err)
            }

            val discovered = mutableListOf<RemoteSkillSummary>()
            for ((repo, stars) in repoCandidates.take(5)) {
                runCatching {
                    scanRepository(repo, token, semaphore, starsOverride = stars, maxSkills = 12)
                }.onSuccess { discovered += it }
            }

            // Also include any matching curated cached skills
            val curatedMatches = loadCached().filter {
                it.name.contains(clean, ignoreCase = true) ||
                    it.description.contains(clean, ignoreCase = true) ||
                    it.repo.contains(clean, ignoreCase = true) ||
                    it.tags.any { t -> t.contains(clean, ignoreCase = true) }
            }

            val combined = (discovered + curatedMatches).distinctBy { "${it.repo}:${it.path}" }
            Result.success(combined)
        }

    suspend fun importRepoCatalog(ownerRepo: String): Result<List<RemoteSkillSummary>> =
        withContext(dispatchers.io) {
            val slug = extractRepoSlug(ownerRepo) ?: ownerRepo.trim().trim('/')
            if (!slug.contains('/')) {
                return@withContext Result.failure(IllegalArgumentException("Enter a valid owner/repo (e.g. anthropics/skills)"))
            }
            val token = runCatching { gitHubTokenProvider() }.getOrNull()
            runCatching {
                scanRepository(slug, token, Semaphore(6), maxSkills = 40)
            }
        }

    suspend fun downloadRawMarkdown(rawUrl: String): Result<String> = withContext(dispatchers.io) {
        runCatching {
            val normalizedUrl = toRawGitHubUrl(rawUrl)
            val req = Request.Builder()
                .url(normalizedUrl)
                .header("User-Agent", "Neuron-AI/Android")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} fetching $normalizedUrl")
                }
                resp.body?.string()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Empty SKILL.md file")
            }
        }
    }

    private suspend fun scanRepository(
        repo: String,
        token: String?,
        semaphore: Semaphore,
        starsOverride: Int? = null,
        maxSkills: Int = 24
    ): List<RemoteSkillSummary> = coroutineScope {
        val repoMetaUrl = "https://api.github.com/repos/$repo"
        var defaultBranch = "HEAD"
        var stars = starsOverride

        runCatching {
            client.newCall(newGitHubRequest(repoMetaUrl, token)).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    defaultBranch = obj["default_branch"]?.jsonPrimitive?.content ?: "HEAD"
                    stars = stars ?: obj["stargazers_count"]?.jsonPrimitive?.intOrNull
                }
            }
        }

        val treeUrl = "https://api.github.com/repos/$repo/git/trees/$defaultBranch?recursive=1"
        val skillPaths = mutableListOf<String>()
        client.newCall(newGitHubRequest(treeUrl, token)).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("GitHub API HTTP ${resp.code} for $repo")
            }
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val tree = obj["tree"]?.jsonArray ?: return@use
            for (node in tree) {
                val nObj = node.jsonObject
                val type = nObj["type"]?.jsonPrimitive?.content
                val path = nObj["path"]?.jsonPrimitive?.content ?: continue
                if (type == "blob" && (path == "SKILL.md" || path.endsWith("/SKILL.md"))) {
                    skillPaths += path
                }
            }
        }

        skillPaths.take(maxSkills).map { path ->
            async {
                semaphore.withPermit {
                    val rawUrl = "https://raw.githubusercontent.com/$repo/$defaultBranch/$path"
                    val htmlUrl = "https://github.com/$repo/blob/$defaultBranch/$path"
                    val folderFallback = path.substringBeforeLast('/', path)
                        .substringAfterLast('/')
                        .ifBlank { repo.substringAfter('/') }
                    val md = downloadRawMarkdown(rawUrl).getOrNull()
                    if (md != null) {
                        val parsed = SkillMarkdownCodec.parse(
                            markdown = md,
                            fallbackId = folderFallback,
                            sourceRepo = repo,
                            sourcePath = path,
                            sourceUrl = htmlUrl
                        )
                        RemoteSkillSummary(
                            id = parsed.id,
                            name = parsed.name,
                            description = parsed.description,
                            repo = repo,
                            path = path,
                            rawUrl = rawUrl,
                            htmlUrl = htmlUrl,
                            stars = stars,
                            author = repo.substringBefore('/'),
                            tags = parsed.tags
                        )
                    } else {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private suspend fun fetchSingleUrlSummary(url: String): RemoteSkillSummary {
        val rawUrl = toRawGitHubUrl(url)
        val md = downloadRawMarkdown(rawUrl).getOrThrow()
        val parsed = SkillMarkdownCodec.parse(markdown = md, fallbackId = "github-skill", sourceUrl = url)
        return RemoteSkillSummary(
            id = parsed.id,
            name = parsed.name,
            description = parsed.description,
            repo = extractRepoSlug(url) ?: "github",
            path = rawUrl.substringAfterLast('/'),
            rawUrl = rawUrl,
            htmlUrl = url,
            tags = parsed.tags
        )
    }

    private fun extractRepoSlug(input: String): String? {
        val trimmed = input.trim()
        val urlMatch = Regex("""https?://github\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)""").find(trimmed)
        if (urlMatch != null && !trimmed.contains("/blob/")) {
            return urlMatch.groupValues[1].removeSuffix(".git")
        }
        val slugMatch = Regex("""^([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)$""").find(trimmed)
        return slugMatch?.groupValues?.get(1)
    }

    private fun toRawGitHubUrl(url: String): String {
        val clean = url.trim()
        return if (clean.contains("github.com/") && clean.contains("/blob/")) {
            clean.replace("https://github.com/", "https://raw.githubusercontent.com/")
                .replace("/blob/", "/")
        } else {
            clean
        }
    }

    private fun newGitHubRequest(url: String, token: String?): Request =
        Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Neuron-AI/Android")
            .apply {
                if (!token.isNullOrBlank()) {
                    header("Authorization", "Bearer $token")
                }
            }
            .build()

    private fun saveCache(items: List<RemoteSkillSummary>) {
        runCatching {
            val payload = CachedRemoteCatalog(
                fetchedAtEpochMs = System.currentTimeMillis(),
                items = items.map { CachedRemoteItem.from(it) }
            )
            cacheFile.writeText(json.encodeToString(payload))
        }
    }

    private companion object {
        const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours
    }
}
