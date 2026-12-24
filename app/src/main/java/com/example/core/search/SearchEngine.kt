package com.example.core.search

import androidx.compose.runtime.Immutable
import com.example.core.backend.IoDispatchers
import com.example.core.database.AppDatabase
import com.example.core.database.CollectionEntity
import com.example.core.database.FileIndexEntity
import com.example.core.model.SearchQuery
import com.example.core.resolver.MetadataSampler
import kotlinx.coroutines.withContext

@Immutable
data class CollectionSearchHit(
    val collection: CollectionEntity,
    val matchedFiles: List<FileIndexEntity>,
    val collectionNameMatched: Boolean
)

@Immutable
data class SearchResultBundle(
    val collectionHits: List<CollectionSearchHit>,
    val unclassifiedFiles: List<FileIndexEntity>,
    val totalMatches: Int
)

class SearchEngine(private val db: AppDatabase) {

    fun parse(rawInput: String, defaultIncludeHidden: Boolean): SearchQuery {
        val tokens = rawInput.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val includes = mutableListOf<String>()
        val ors = mutableListOf<String>()
        val excludes = mutableListOf<String>()
        var typeFilter: String? = null
        var minSize: Long? = null
        var maxSize: Long? = null
        var collectionFilter: String? = null
        var tagFilter: String? = null
        var includeHidden = defaultIncludeHidden
        var nextIsOr = false

        for (t in tokens) {
            when {
                t.equals("AND", ignoreCase = true) -> nextIsOr = false
                t.equals("OR", ignoreCase = true) -> nextIsOr = true
                t.equals("NOT", ignoreCase = true) -> Unit
                t.startsWith("-") && t.length > 1 -> excludes.add(t.drop(1))
                t.startsWith("type:", ignoreCase = true) -> typeFilter = t.substringAfter(":").lowercase()
                t.startsWith("collection:", ignoreCase = true) -> collectionFilter = t.substringAfter(":")
                t.startsWith("tag:", ignoreCase = true) -> tagFilter = t.substringAfter(":")
                t.startsWith("hidden:", ignoreCase = true) -> includeHidden = t.substringAfter(":").toBooleanStrictOrNull() ?: includeHidden
                t.startsWith("size:>", ignoreCase = true) -> minSize = parseSize(t.substringAfter(">"))
                t.startsWith("size:<", ignoreCase = true) -> maxSize = parseSize(t.substringAfter("<"))
                else -> {
                    if (nextIsOr) {
                        if (includes.isNotEmpty()) {
                            ors.add(includes.removeAt(includes.lastIndex))
                        }
                        ors.add(t)
                        nextIsOr = false
                    } else {
                        includes.add(t)
                    }
                }
            }
        }

        return SearchQuery(
            raw = rawInput,
            includeTerms = includes,
            orTerms = ors,
            excludeTerms = excludes,
            typeFilter = typeFilter,
            minSizeBytes = minSize,
            maxSizeBytes = maxSize,
            collectionFilter = collectionFilter,
            tagFilter = tagFilter,
            includeHidden = includeHidden
        )
    }

    suspend fun search(rawInput: String, defaultIncludeHidden: Boolean): SearchResultBundle =
        withContext(IoDispatchers.scan) {
            val query = parse(rawInput, defaultIncludeHidden)
            if (query.raw.isBlank()) return@withContext SearchResultBundle(emptyList(), emptyList(), 0)

            val primaryTerm = query.includeTerms.firstOrNull()
                ?.replace("*", "")?.replace("?", "")
                ?: query.orTerms.firstOrNull()?.replace("*", "")?.replace("?", "")
                ?: ""

            val candidates = if (primaryTerm.isNotBlank()) {
                val ftsToken = buildFtsPrefixQuery(primaryTerm)
                val ftsHits = if (ftsToken != null) {
                    runCatching { db.fileIndexDao().searchFts(ftsToken, query.includeHidden, limit = 300) }
                        .getOrDefault(emptyList())
                } else emptyList()
                val likeHits = if (ftsHits.size < 40) {
                    db.fileIndexDao().searchByTerm(primaryTerm, query.includeHidden, limit = 400)
                } else emptyList()
                (ftsHits + likeHits).distinctBy { it.id }
            } else {
                db.fileIndexDao().getRecentOrAllLimited(query.includeHidden, limit = 500)
            }

            val filtered = candidates.filter { item -> matchesQuery(item, query) }
            val allCollections = db.collectionDao().getAllSync()
            val colMap = allCollections.associateBy { it.id }

            // Aggregate hits into owning collections
            val grouped = mutableMapOf<Long, MutableList<FileIndexEntity>>()
            val loose = mutableListOf<FileIndexEntity>()

            for (item in filtered) {
                val cid = item.collectionId
                if (cid != null && cid in colMap) {
                    grouped.getOrPut(cid) { mutableListOf() }.add(item)
                } else {
                    loose.add(item)
                }
            }

            // Also include collections whose name/tags match directly even if no individual child returned
            for (col in allCollections) {
                if (col.id !in grouped && matchesCollectionDirect(col, query)) {
                    grouped[col.id] = mutableListOf()
                }
            }

            val colHits = grouped.mapNotNull { (cid, files) ->
                val col = colMap[cid] ?: return@mapNotNull null
                val nameHit = primaryTerm.isNotBlank() && col.name.contains(primaryTerm, ignoreCase = true)
                CollectionSearchHit(col, files, nameHit)
            }.sortedByDescending { it.matchedFiles.size + if (it.collectionNameMatched) 5 else 0 }

            SearchResultBundle(
                collectionHits = colHits,
                unclassifiedFiles = loose,
                totalMatches = filtered.size + colHits.count { it.matchedFiles.isEmpty() }
            )
        }

    private fun matchesQuery(item: FileIndexEntity, q: SearchQuery): Boolean {
        val haystack = "${item.name} ${item.path} ${item.collectionName.orEmpty()} ${item.tagsCache.orEmpty()}"
        for (term in q.includeTerms) {
            if (!wildcardMatch(haystack, term)) return false
        }
        if (q.orTerms.isNotEmpty() && q.orTerms.none { wildcardMatch(haystack, it) }) return false
        if (q.excludeTerms.any { haystack.contains(it, ignoreCase = true) }) return false

        q.minSizeBytes?.let { if (item.size < it) return false }
        q.maxSizeBytes?.let { if (item.size > it) return false }
        q.collectionFilter?.let { cf ->
            if (item.collectionName?.contains(cf, ignoreCase = true) != true) return false
        }
        q.tagFilter?.let { tf ->
            if (item.tagsCache?.contains(tf, ignoreCase = true) != true) return false
        }
        q.typeFilter?.let { tf ->
            val ok = when (tf) {
                "image", "img", "pic" -> MetadataSampler.isImage(item.name)
                "video", "vid" -> MetadataSampler.isVideo(item.name)
                "audio", "music" -> MetadataSampler.isAudio(item.name)
                "doc", "document" -> MetadataSampler.isDoc(item.name)
                "archive", "zip" -> MetadataSampler.isArchive(item.name)
                "project", "code", "godot", "unity" -> MetadataSampler.isProjectOrCode(item.name)
                "apk", "app" -> MetadataSampler.isApk(item.name)
                "dir", "folder" -> item.isDirectory
                else -> item.mimeType.contains(tf, ignoreCase = true)
            }
            if (!ok) return false
        }
        return true
    }

    private fun matchesCollectionDirect(col: CollectionEntity, q: SearchQuery): Boolean {
        if (q.minSizeBytes != null && col.totalSize < q.minSizeBytes) return false
        if (q.maxSizeBytes != null && col.totalSize > q.maxSizeBytes) return false
        if (q.typeFilter != null && !col.type.name.contains(q.typeFilter, ignoreCase = true) &&
            !col.type.displayName.contains(q.typeFilter, ignoreCase = true)
        ) return false
        if (q.includeTerms.isEmpty() && q.orTerms.isEmpty()) return false
        val hay = "${col.name} ${col.type.displayName} ${col.sourceLabel.orEmpty()}"
        return q.includeTerms.all { wildcardMatch(hay, it) } &&
            (q.orTerms.isEmpty() || q.orTerms.any { wildcardMatch(hay, it) }) &&
            q.excludeTerms.none { hay.contains(it, ignoreCase = true) }
    }

    private fun wildcardMatch(haystack: String, term: String): Boolean {
        if (!term.contains('*') && !term.contains('?')) {
            return haystack.contains(term, ignoreCase = true)
        }
        val regexStr = Regex.escape(term)
            .replace("\\*", ".*")
            .replace("\\?", ".")
        return Regex(regexStr, RegexOption.IGNORE_CASE).containsMatchIn(haystack)
    }

    private fun buildFtsPrefixQuery(term: String): String? {
        val cleaned = term.replace(Regex("""["'*():^~]"""), " ").trim()
        if (cleaned.isEmpty()) return null
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        return words.joinToString(" ") { w ->
            if (w.all { it.code < 128 && (it.isLetterOrDigit() || it == '_' || it == '-') }) "${w}*" else w
        }
    }

    private fun parseSize(raw: String): Long? {
        val s = raw.trim().uppercase()
        val num = s.takeWhile { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return null
        val unit = s.dropWhile { it.isDigit() || it == '.' }
        val mul = when {
            unit.startsWith("G") -> 1024L * 1024L * 1024L
            unit.startsWith("M") -> 1024L * 1024L
            unit.startsWith("K") -> 1024L
            else -> 1L
        }
        return (num * mul).toLong()
    }
}
