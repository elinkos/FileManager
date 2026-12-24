package com.example.core.model

enum class CollectionType(val displayName: String) {
    COMIC("漫画"),
    ALBUM("音乐专辑"),
    SERIES("剧集"),
    COURSE("课程"),
    PROJECT("项目"),
    PHOTO_SET("相册"),
    ARCHIVE("压缩包合集"),
    UNKNOWN("未分类")
}

enum class CollectionSourceType { FOLDER, ARCHIVE }

enum class CollectionStatus(val displayName: String) {
    CANDIDATE("待确认"),
    CONFIRMED("已确认"),
    LOCKED("已锁定"),
    REJECTED("已否定"),
    SPLIT("已拆分"),
    MISSING("已失联")
}

enum class BackendType(val displayName: String) {
    LOCAL("本地存储"),
    SAF("SAF 目录树"),
    MEDIA_STORE("媒体库"),
    SHIZUKU("Shizuku")
}

enum class BackendFlag {
    CREATE, DELETE, RENAME, COPY, MOVE, TRASH, RESTORE
}

enum class MemberRole(val displayName: String) {
    COVER("封面"),
    MEMBER("成员"),
    METADATA("元数据")
}

enum class MemberStatus { PRESENT, MISSING, TRASHED }

enum class TagDimension(val displayName: String) {
    TYPE("类型"),
    THEME("主题"),
    SOURCE("来源"),
    STATUS("状态"),
    CUSTOM("自定义")
}

enum class CorrectionPatternType {
    NAME_PATTERN, DIR_PATTERN, MIME_PATTERN, EXACT_PATH
}

enum class CorrectionAction { BOOST, SUPPRESS, REJECT }

enum class ConflictPolicy(val displayName: String) {
    SKIP("跳过"),
    OVERWRITE("覆盖"),
    KEEP_BOTH("保留两者"),
    NEWER_OR_LARGER("保留较新或较大")
}

enum class VerificationLevel(val displayName: String) {
    NONE("不校验"),
    SIZE_ONLY("校验大小"),
    SHA256("严格 SHA-256")
}

enum class TrashType(val displayName: String) {
    SYSTEM_TRASH("系统回收站"),
    SAME_VOLUME_DOT_TRASH("同卷隐藏回收站"),
    PRIVATE_DIR_FALLBACK("应用私有回退")
}

enum class DuplicateVerificationLevel { FAST, DETERMINISTIC_SAMPLE, FULL_SHA256 }

enum class TransferDirection { SEND, RECEIVE }

enum class TransferStatus(val displayName: String) {
    PENDING("等待中"),
    ACCEPTED("已接受"),
    REJECTED("已拒绝"),
    COMPLETED("已完成"),
    CANCELED("已取消"),
    FAILED("失败")
}

enum class PendingIntakeStatus(val displayName: String) {
    PENDING("待归档"),
    MERGED("已合并"),
    NEW_COLLECTION("已建合集"),
    SAVED_AS_FILES("存为普通文件"),
    DISCARDED("已丢弃")
}

enum class SortField(val displayName: String) {
    NAME("名称（自然排序）"),
    SIZE("大小"),
    MODIFIED("修改时间"),
    TYPE("类型"),
    ITEM_COUNT("项数")
}

enum class BrowserViewMode(val displayName: String) {
    LIST("列表"),
    COMPACT("紧凑"),
    GRID("网格")
}

enum class TaskType(val displayName: String) {
    SCAN("扫描与合集识别"),
    AUDIT("存储查账与查重"),
    FILE_OP("文件复制/移动"),
    ARCHIVE("压缩/解压"),
    RENAME("批量更名"),
    TRANSFER("LocalSend 传输")
}

enum class OrganizePlanStatus(val displayName: String) {
    DRAFT("草稿"),
    APPLYING("执行中"),
    APPLIED("已应用"),
    FAILED("失败"),
    ROLLED_BACK("已回滚")
}

enum class OrganizeActionType(val displayName: String) {
    MOVE("移动"),
    RENAME("重命名"),
    TAG("打标签"),
    CLEAN("清理至回收站")
}

enum class OrganizeActionStatus {
    PENDING, DONE, FAILED, ROLLED_BACK
}

enum class TransferTxState(val displayName: String) {
    PENDING("准备中"),
    COPYING("复制中"),
    VERIFYING("校验中"),
    COMMITTED("已提交"),
    ROLLING_BACK("回滚中"),
    ROLLED_BACK("已回滚"),
    FAILED("失败")
}

enum class ArchiveFormat(val displayName: String, val ext: String) {
    ZIP("ZIP", "zip"),
    TAR("TAR", "tar"),
    TAR_GZ("TAR.GZ", "tar.gz"),
    SEVEN_Z("7Z", "7z")
}

enum class ZipCompressionLevel(val displayName: String) {
    STORE("仅打包 (0%)"),
    FAST("快速压缩"),
    NORMAL("标准压缩"),
    MAXIMUM("极限压缩")
}

enum class RenameSortBy(val displayName: String) {
    ORIGINAL("保持原序"),
    NATURAL_NAME("自然名称"),
    MODIFIED_TIME("修改时间"),
    EXIF_DATE_TAKEN("EXIF 拍摄时间")
}

enum class ChatMessageKind(val displayName: String) {
    TEXT("文本消息"),
    FILE_BATCH("文件传输"),
    COLLECTION_BATCH("合集传输"),
    PASSWORD_NOTE("解压口令")
}

enum class ReceiveDisposition(val displayName: String) {
    PENDING_INTAKE("放入待归档"),
    DIRECT_FOLDER("直存接收目录"),
    NEW_COLLECTION("立即建为合集")
}

enum class FileCategory(val displayName: String) {
    IMAGES("图片"),
    VIDEOS("视频"),
    AUDIO("音频"),
    DOCS("文档"),
    ARCHIVES("压缩包"),
    PROJECTS("工程/代码"),
    APKS("安装包")
}

