package com.jmviewer.data

/** 列表卡片：搜索结果、分类列表、相关推荐共用 */
data class ComicItem(
    val id: String,
    val name: String,
    val author: String = "",
    val category: String = "",
    val updateAt: Long = 0L,
    val addDate: String = "",
    val tags: List<String> = emptyList(),
    val cover: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
    val sourceKey: String = "",
)

data class SeriesItem(
    val id: String,
    val name: String,
    val sort: Int = 0,
)

data class AlbumDetail(
    val id: String,
    val name: String,
    val description: String = "",
    val addTime: String = "",
    val totalPhotos: Int = 0,
    val totalViews: String = "",
    val likes: String = "",
    val commentTotal: String = "",
    val authors: List<String> = emptyList(),
    /** 汉化组。服务端不同版本字段名不一致，解析时做了多键兜底 + 标题前缀推断 */
    val translators: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val works: List<String> = emptyList(),
    val actors: List<String> = emptyList(),
    val seriesId: String = "0",
    val series: List<SeriesItem> = emptyList(),
    val related: List<ComicItem> = emptyList(),
    val isFavorite: Boolean = false,
    val cover: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
    val sourceKey: String = "",
    val url: String = "",
    val status: String = "",
    val uploader: String = "",
    val subId: String = "",
) {
    /** 是否是多章节本（合集） */
    val isSeries: Boolean get() = series.size > 1
}

data class ChapterDetail(
    val id: String,
    val name: String,
    val images: List<String> = emptyList(),
    val seriesId: String = "0",
    val tags: List<String> = emptyList(),
    val imageHeaders: Map<String, Map<String, String>> = emptyMap(),
    val sourceKey: String = "",
    /** 仅含内部字段的附加章节信息，例如源站原生章节 ID。 */
    val rawChapterId: String = "",
) {
    val pageCount: Int get() = images.size
}

data class SearchResult(
    val total: Int,
    val page: Int,
    val items: List<ComicItem>,
    val tagSuggestions: List<String> = emptyList(),
    val redirectAlbumId: String? = null,
)

/** 评论区一条。字段名跟服务端走：cid / username / content / addtime / likes */
data class AlbumComment(
    val id: String,
    val user: String,
    val content: String,
    val time: String = "",
    val likes: String = "",
    val isMine: Boolean = false,
) {
    val hasContent: Boolean get() = content.isNotBlank()
}

/** 评论一页。total 是服务端给的总条数，用来算能不能继续翻 */
data class CommentPage(
    val items: List<AlbumComment> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
) {
    val maxPage: Int get() = if (total <= 0) 1 else (total + PAGE_SIZE - 1) / PAGE_SIZE

    companion object {
        const val PAGE_SIZE = 20
    }
}
