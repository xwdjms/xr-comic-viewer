package com.jmviewer.data

import android.content.Context
import android.content.SharedPreferences

/** 全局设置：只保存阅读偏好与当前用户导入的源 key，不包含任何站点账号信息。 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("xr_comic_prefs", Context.MODE_PRIVATE)

    /** 当前选中的漫画源 key；未导入任何源或未选中时为空字符串。 */
    var activeSource: String
        get() = sp.getString(KEY_ACTIVE_SOURCE, "") ?: ""
        set(v) = sp.edit().putString(KEY_ACTIVE_SOURCE, v).apply()

    /** 是否已经尝试释放 APK 内置的默认规则；用户删光规则后不再自动补回。 */
    var bundledRulesSeeded: Boolean
        get() = sp.getBoolean(KEY_BUNDLED_RULES_SEEDED, false)
        set(v) = sp.edit().putBoolean(KEY_BUNDLED_RULES_SEEDED, v).apply()

    /** 内置规则列表布局版本；v3.1.0 起看漫画排首位、优酷漫画排末位（只迁移一次）。 */
    var bundledRulesLayoutVersion: Int
        get() = sp.getInt(KEY_BUNDLED_RULES_LAYOUT_VERSION, 0)
        set(v) = sp.edit().putInt(KEY_BUNDLED_RULES_LAYOUT_VERSION, v).apply()

    /** 阅读方向：true = 从右往左（日漫） */
    var rightToLeft: Boolean
        get() = sp.getBoolean(KEY_RTL, true)
        set(v) = sp.edit().putBoolean(KEY_RTL, v).apply()

    /** 阅读模式：0 = 左右翻页，1 = 上下滚动 */
    var readMode: Int
        get() = sp.getInt(KEY_READ_MODE, 0)
        set(v) = sp.edit().putInt(KEY_READ_MODE, v).apply()

    /** 页面布局：0 = 单页，1 = 双页，2 = 自动（宽屏双页） */
    var pageLayout: Int
        get() = sp.getInt(KEY_PAGE_LAYOUT, 2)
        set(v) = sp.edit().putInt(KEY_PAGE_LAYOUT, v).apply()

    /** 是否预加载后面若干页 */
    var preload: Boolean
        get() = sp.getBoolean(KEY_PRELOAD, true)
        set(v) = sp.edit().putBoolean(KEY_PRELOAD, v).apply()

    /** 预加载页数（当前页之后 N 页） */
    var preloadCount: Int
        get() = sp.getInt(KEY_PRELOAD_COUNT, 5)
        set(v) = sp.edit().putInt(KEY_PRELOAD_COUNT, v.coerceIn(0, 12)).apply()

    /** 阅读页双指缩放 */
    var zoomEnabled: Boolean
        get() = sp.getBoolean(KEY_ZOOM, true)
        set(v) = sp.edit().putBoolean(KEY_ZOOM, v).apply()

    /** 全屏（隐藏状态栏） */
    var fullscreen: Boolean
        get() = sp.getBoolean(KEY_FULLSCREEN, true)
        set(v) = sp.edit().putBoolean(KEY_FULLSCREEN, v).apply()

    /** 阅读时保持屏幕常亮 */
    var keepScreenOn: Boolean
        get() = sp.getBoolean(KEY_KEEP_ON, true)
        set(v) = sp.edit().putBoolean(KEY_KEEP_ON, v).apply()

    /** 是否显示页码 */
    var showPageNumber: Boolean
        get() = sp.getBoolean(KEY_PAGE_NUMBER, true)
        set(v) = sp.edit().putBoolean(KEY_PAGE_NUMBER, v).apply()

    /** 缩略图最大边 */
    var maxImageSide: Int
        get() = sp.getInt(KEY_MAX_SIDE, 3000)
        set(v) = sp.edit().putInt(KEY_MAX_SIDE, v).apply()

    /** 阅读进度为空的章节是否跳过 */
    var autoMarkRead: Boolean
        get() = sp.getBoolean(KEY_AUTO_MARK_READ, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_MARK_READ, v).apply()

    private companion object {
        const val KEY_ACTIVE_SOURCE = "active_source"
        const val KEY_BUNDLED_RULES_SEEDED = "bundled_rules_seeded"
        const val KEY_BUNDLED_RULES_LAYOUT_VERSION = "bundled_rules_layout_version"
        const val KEY_RTL = "rtl"
        const val KEY_READ_MODE = "read_mode"
        const val KEY_PAGE_LAYOUT = "page_layout"
        const val KEY_PRELOAD = "preload"
        const val KEY_PRELOAD_COUNT = "preload_count"
        const val KEY_ZOOM = "zoom"
        const val KEY_FULLSCREEN = "fullscreen"
        const val KEY_KEEP_ON = "keep_screen_on"
        const val KEY_PAGE_NUMBER = "page_number"
        const val KEY_MAX_SIDE = "max_side"
        const val KEY_AUTO_MARK_READ = "auto_mark_read"
    }
}
