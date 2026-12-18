package eu.kanade.tachiyomi.extension.zh.inkshelf

import android.content.SharedPreferences
import android.os.SystemClock
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonRequestBody
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.Credentials
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

@Source
class InkShelf(
    override val lang: String,
    override val id: Long,
) : KeiSource(),
    ConfigurableSource,
    UnmeteredSource {

    private val preferences: SharedPreferences by getPreferencesLazy()

    override val name: String = "InkShelf"

    override val baseUrl: String
        get() = preferences.getString(PREF_ADDRESS, "")!!.trim().trimEnd('/')

    private val username: String
        get() = preferences.getString(PREF_USERNAME, "")!!.trim()

    private val password: String
        get() = preferences.getString(PREF_PASSWORD, "")!!

    private val sessionCookie = AtomicReference<String?>(null)
    private val loginMutex = Mutex()

    @Volatile
    private var useBasicAuth = false

    @Volatile
    private var authenticatedServer = ""

    @Volatile
    private var authenticatedAt = 0L

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        addInterceptor { chain ->
            val request = chain.request()
            val cookie = sessionCookie.get()
            if (cookie.isNullOrBlank()) {
                chain.proceed(request)
            } else {
                chain.proceed(
                    request.newBuilder()
                        .header("Cookie", cookie)
                        .build(),
                )
            }
        }
    }

    override fun Headers.Builder.configureHeaders(): Headers.Builder = apply {
        set("Accept", "application/json")
        if (useBasicAuth && username.isNotBlank()) {
            set("Authorization", Credentials.basic(username, password))
        }
    }

    private suspend fun authenticate(force: Boolean = false) {
        loginMutex.withLock {
            val server = baseUrl
            if (server.isBlank()) {
                throw Exception("请先在 InkShelf 扩展设置中填写服务器地址，例如 http://192.168.1.4:14777")
            }
            if (server.toHttpUrlOrNull() == null) {
                throw Exception("InkShelf 服务器地址无效")
            }
            val now = SystemClock.elapsedRealtime()
            if (
                !force &&
                authenticatedServer == server &&
                now - authenticatedAt in 0 until AUTH_CACHE_MS &&
                (useBasicAuth || !sessionCookie.get().isNullOrBlank())
            ) {
                return@withLock
            }

            val status = try {
                client.get("$server/api/auth/status", Fetch.XHR).parseAs<AuthStatusDto>()
            } catch (error: HttpException) {
                throw when (error.code) {
                    429 -> Exception("InkShelf 请求过于频繁，请稍后重试")
                    else -> Exception("InkShelf 服务返回 HTTP ${error.code}")
                }
            } catch (error: Exception) {
                throw Exception("无法连接 InkShelf：${error.message ?: server}")
            }

            when (status.mode) {
                "basic" -> {
                    useBasicAuth = true
                    if (username.isBlank() || password.isBlank()) {
                        throw Exception("InkShelf 正在使用 APP_PASSWORD 兼容模式，请填写用户名和密码")
                    }
                    authenticatedServer = server
                    authenticatedAt = now
                    return@withLock
                }
                "accounts" -> {
                    useBasicAuth = false
                    if (!force && status.authenticated) {
                        authenticatedServer = server
                        authenticatedAt = now
                        return@withLock
                    }
                    if (status.setupRequired) {
                        throw Exception("InkShelf 尚未初始化，请先在浏览器中创建管理员账号")
                    }
                    if (username.isBlank() || password.isBlank()) {
                        throw Exception("请先在 InkShelf 扩展设置中填写用户名和密码")
                    }
                    val response = try {
                        client.post(
                            "$server/api/auth/login",
                            Fetch.XHR,
                            LoginRequestDto(username, password).toJsonRequestBody(),
                        )
                    } catch (error: HttpException) {
                        throw when (error.code) {
                            401 -> Exception("InkShelf 登录失败，请检查用户名和密码")
                            429 -> Exception("InkShelf 登录尝试过于频繁，请稍后重试")
                            in 500..599 -> Exception("InkShelf 服务器暂时不可用（HTTP ${error.code}）")
                            else -> Exception("InkShelf 登录失败（HTTP ${error.code}）")
                        }
                    } catch (error: Exception) {
                        throw Exception("InkShelf 登录失败：${error.message ?: "网络错误"}")
                    }
                    val cookie = response.headers.values("Set-Cookie")
                        .firstOrNull { it.startsWith("inkshelf_session=") }
                        ?.substringBefore(';')
                    if (cookie.isNullOrBlank()) {
                        throw Exception("InkShelf 登录响应中没有会话 Cookie")
                    }
                    sessionCookie.set(cookie)
                    authenticatedServer = server
                    authenticatedAt = now
                    return@withLock
                }
                else -> throw Exception("不支持的 InkShelf 认证模式：${status.mode}")
            }
        }
    }

    private suspend inline fun <reified T> getJson(path: String): T {
        authenticate()
        val url = if (path.startsWith("http://") || path.startsWith("https://")) {
            path
        } else {
            "$baseUrl$path"
        }
        return try {
            client.get(url, Fetch.XHR).parseAs<T>()
        } catch (error: HttpException) {
            if (error.code == 401) {
                sessionCookie.set(null)
                authenticatedAt = 0L
                authenticate(force = true)
                try {
                    client.get(url, Fetch.XHR).parseAs<T>()
                } catch (retryError: HttpException) {
                    if (retryError.code == 401) {
                        throw Exception("InkShelf 认证失败，请检查用户名和密码")
                    }
                    throw retryError
                }
            } else {
                throw error
            }
        }
    }

    private suspend fun fetchSeries(query: String = "", type: String = "", rating: String = "", sort: String = "title"): List<SeriesDto> {
        val params = buildList {
            if (query.isNotBlank()) add("q" to query.trim())
            if (type.isNotBlank()) add("type" to type)
            if (rating.isNotBlank()) add("rating" to rating)
            if (sort.isNotBlank()) add("sort" to sort)
        }
        val suffix = if (params.isEmpty()) {
            ""
        } else {
            params.joinToString("&", prefix = "?") { (key, value) ->
                "$key=${URLEncoder.encode(value, "UTF-8")}"
            }
        }
        return getJson<SeriesResponseDto>("/api/series$suffix").series
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), hasNextPage = false)
        return MangasPage(fetchSeries(sort = "title").map { it.toSManga() }, hasNextPage = false)
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), hasNextPage = false)
        return MangasPage(fetchSeries(sort = "updated").map { it.toSManga() }, hasNextPage = false)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (page > 1) return MangasPage(emptyList(), hasNextPage = false)
        val type = filters.firstInstanceOrNull<ContentTypeFilter>()?.let {
            CONTENT_TYPES.getOrNull(it.state).orEmpty()
        }.orEmpty()
        val rating = filters.firstInstanceOrNull<AgeRatingFilter>()?.let {
            AGE_RATINGS.getOrNull(it.state).orEmpty()
        }.orEmpty()
        val sort = filters.firstInstanceOrNull<SortFilter>()?.let {
            SORTS.getOrNull(it.state) ?: "title"
        } ?: "title"
        return MangasPage(
            fetchSeries(query = query, type = type, rating = rating, sort = sort).map { it.toSManga() },
            hasNextPage = false,
        )
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val seriesId = manga.url.substringAfterLast('/')
        val dto = getJson<SeriesDto>("/api/series/$seriesId")
        return SMangaUpdate(
            manga = { if (fetchDetails) dto.toSManga() else manga },
            chapters = { if (fetchChapters) dto.toChapters() else chapters },
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val comicPath = chapter.url.substringBefore('?')
        val comicUrl = if (comicPath.startsWith("http://") || comicPath.startsWith("https://")) {
            comicPath
        } else {
            "$baseUrl$comicPath"
        }
        val comic = getJson<ComicDto>(comicUrl)
        return (0 until comic.pageCount).map { index ->
            Page(
                index = index,
                imageUrl = "$comicUrl/pages/$index",
            )
        }
    }

    override fun getImageRequest(page: Page) = super.getImageRequest(page).newBuilder()
        .header("Accept", "image/avif,image/webp,image/png,image/jpeg,image/gif,image/svg+xml,*/*;q=0.8")
        .build()

    protected override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        listOf(
            ContentTypeFilter(),
            AgeRatingFilter(),
            SortFilter(),
        ),
    )

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val addressSummary: (String) -> String = {
            it.ifBlank { "例如 http://192.168.1.4:14777（Android 设备不能使用 127.0.0.1）" }
        }
        screen.addPreference(
            EditTextPreference(screen.context).apply {
                key = PREF_ADDRESS
                title = "InkShelf 服务器地址"
                summary = addressSummary(baseUrl)
                setDefaultValue("")
                setOnBindEditTextListener { editText ->
                    editText.inputType =
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                }
            },
        )
        screen.addPreference(
            EditTextPreference(screen.context).apply {
                key = PREF_USERNAME
                title = "用户名"
                summary = username.ifBlank { "InkShelf 账号用户名" }
                setDefaultValue("")
            },
        )
        screen.addPreference(
            EditTextPreference(screen.context).apply {
                key = PREF_PASSWORD
                title = "密码"
                summary =
                    if (password.isBlank()) {
                        "InkShelf 账号密码"
                    } else {
                        "已设置，点击修改"
                    }
                setDefaultValue("")
                setOnBindEditTextListener { editText ->
                    editText.inputType =
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
            },
        )
    }

    private fun SeriesDto.toSManga(): SManga {
        val authorName = author.trim()
        val circleName = circle.trim()
        return SManga(
            url = "/api/series/$id",
            title = title.ifBlank { "未命名漫画" },
            thumbnailUrl = "$baseUrl/api/series/$id/cover?v=${updatedAt.orEmpty()}",
            author = circleName.ifBlank { authorName }.takeIf { it.isNotBlank() },
            artist = authorName.takeIf { it.isNotBlank() },
            description = description.takeIf { it.isNotBlank() },
            genres = tags.map { it.name }.filter { it.isNotBlank() },
            status = when (status) {
                "ongoing" -> SManga.Status.ONGOING
                "completed" -> SManga.Status.COMPLETED
                "hiatus" -> SManga.Status.ON_HIATUS
                "cancelled" -> SManga.Status.CANCELLED
                else -> SManga.Status.UNKNOWN
            },
            initialized = true,
        )
    }

    private fun SeriesDto.toChapters(): List<SChapter> {
        val orderedChapters = chapters.sortedWith(
            compareBy<ChapterDto> { it.order }
                .thenBy { it.label }
                .thenBy { it.id },
        )
        return orderedChapters.mapIndexed { index, chapter ->
            val label = chapter.label.trim()
            val chapterTitle = chapter.title.trim()
            val displayName = when {
                label.isBlank() -> chapterTitle.ifBlank { "未命名章节" }
                chapterTitle.isBlank() || chapterTitle == label || chapterTitle == title -> label
                else -> "$label · $chapterTitle"
            }
            SChapter.create().apply {
                // Versioned chapter identity forces Mihon to drop legacy rows whose
                // chapter numbers were saved incorrectly, then insert a clean 1..N list.
                url = "$baseUrl/api/comics/${chapter.id}?schema=$CHAPTER_SCHEMA_VERSION"
                name = displayName
                // Match official local-library extensions: dense sequence plus newest-first order.
                chapterNumber = (index + 1).toFloat()
                scanlators = emptyList()
                dateUpload = parseDate(chapter.updatedAt)
            }
        }.sortedByDescending { it.chapterNumber }
    }

    private fun parseDate(value: String?): Long = runCatching {
        Instant.parse(value ?: "").toEpochMilli()
    }.getOrDefault(0L)

    private class ContentTypeFilter : Filter.Select<String>(
        "类型",
        arrayOf("全部类型", "日漫", "国漫", "韩漫", "欧美漫画", "条漫", "同人志", "画集", "轻小说", "其他", "未设置"),
        0,
    )

    private class AgeRatingFilter : Filter.Select<String>(
        "年龄分级",
        arrayOf("全部分级", "全年龄", "青少年", "成熟内容", "成人内容", "未分级", "未设置"),
        0,
    )

    private class SortFilter : Filter.Select<String>(
        "排序",
        arrayOf("标题", "最近更新"),
        0,
    )

    companion object {
        private const val PREF_ADDRESS = "Address"
        private const val PREF_USERNAME = "Username"
        private const val PREF_PASSWORD = "Password"
        private const val AUTH_CACHE_MS = 5 * 60 * 1000L
        private const val CHAPTER_SCHEMA_VERSION = 3

        private val CONTENT_TYPES = listOf(
            "",
            "manga",
            "manhua",
            "manhwa",
            "comic",
            "webtoon",
            "doujinshi",
            "artbook",
            "novel",
            "other",
            "__unset__",
        )

        private val AGE_RATINGS = listOf(
            "",
            "all",
            "teen",
            "mature",
            "explicit",
            "unknown",
            "__unset__",
        )

        private val SORTS = listOf("title", "updated")
    }
}

@Serializable
private data class AuthStatusDto(
    val mode: String = "",
    val setupRequired: Boolean = false,
    val authenticated: Boolean = false,
)

@Serializable
private data class LoginRequestDto(
    val username: String,
    val password: String,
)

@Serializable
private data class SeriesResponseDto(
    val series: List<SeriesDto> = emptyList(),
)

@Serializable
private data class SeriesDto(
    val id: String,
    val title: String = "",
    val author: String = "",
    val circle: String = "",
    val description: String = "",
    val status: String = "",
    val updatedAt: String? = null,
    val tags: List<TagDto> = emptyList(),
    val chapters: List<ChapterDto> = emptyList(),
)

@Serializable
private data class TagDto(
    val name: String = "",
)

@Serializable
private data class ChapterDto(
    val id: String,
    val title: String = "",
    val label: String = "",
    val order: Int = 0,
    val updatedAt: String? = null,
)

@Serializable
private data class ComicDto(
    val id: String,
    val pageCount: Int = 0,
)
