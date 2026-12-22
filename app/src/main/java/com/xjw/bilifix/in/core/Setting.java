package com.xjw.bilifix.in.core;

/** The switches on the BiliFix settings page, in the order it shows them. */
public enum Setting {
    ARTICLE_FIX("bilifix_article_fix_enabled", Group.REPAIR,
            "修复新版专栏", "支持查看新版专栏内容"),
    DYNAMIC_ARTICLE_FIX("bilifix_dynamic_article_fix_enabled", Group.REPAIR,
            "修复动态缺失", "修复动态无法显示新专栏投稿内容，与修复专栏配合使用最佳"),
    REGION_FIX("bilifix_region_fix_enabled", Group.REPAIR,
            "修复分区", "替换国际版分区接口"),
    RELATION_FIX("bilifix_relation_fix_enabled", Group.REPAIR,
            "修复关注与粉丝列表", "解决提示未登录问题"),
    WALLET_FIX("bilifix_wallet_fix_enabled", Group.REPAIR,
            "修复钱包页", "替换webview页面"),
    SPACE_DOMESTIC_MODULES("bilifix_space_domestic_modules_enabled", Group.REPAIR,
            "修复完整主页", "显示用户主页中充电，小店，收藏集等本地化入口"),
    PAID_EMOTICON_FIX("bilifix_paid_emoticon_fix_enabled", Group.REPAIR,
            "修复付费表情", "支持显示和发送装扮付费表情包"),
    AUDIO_VIDEO_SYNC("bilifix_audio_video_sync_enabled", Group.REPAIR,
            "修复视频音画不同步", "针对部分特殊设备，没这个问题不要开启"),
    STORY_PLAYBACK_RECOVERY("bilifix_story_playback_recovery_enabled", Group.REPAIR,
            "自动修复竖屏视频加载异常", "长时间运行时概率出现，没这个问题不要开启"),
    PLAYBACK_ROUTE_SWITCH("bilifix_playback_route_switch_enabled", Group.REPAIR,
            "优化视频播放线路（试验性）",
            "尝试自动调整同码流线路顺序，优化PCDN线路选择，效果未知，播放卡顿可以尝试开启，欢迎提供反馈信息"),
    FOLDED_COMMENTS("bilifix_folded_comments_enabled", Group.REPAIR,
            "显示折叠评论", "评论列表到底后继续加载被折叠的评论"),
    OFFICIAL_MESSAGE_FIX("bilifix_official_message_fix_enabled", Group.REPAIR,
            "修复消息中心", "修复服务通知等消息加载异常，补全部分消息通道"),
    SYSTEM_SHARE("bilifix_system_share_enabled", Group.ENHANCE,
            "系统分享", "为部分图片分享增加系统分享按钮"),
    // Keeps the key of the combined switch it was split from, so it stays on for its users.
    PROFILE_IP_LOCATION("bilifix_ip_location_enabled", Group.ENHANCE,
            "主页显示IP属地", "用户主页显示IP属地"),
    COMMENT_IP_LOCATION("bilifix_comment_ip_location_enabled", Group.ENHANCE,
            "评论区显示IP属地（已弃用）", "国际版已原生支持显示，非必要请勿再次开启"),
    AI_SUBTITLE("bilifix_ai_subtitle_enabled", Group.ENHANCE,
            "字幕增强", "获取由b站AI生成的视频字幕资源"),
    AI_COMMENT_TRANSLATION("bilifix_ai_comment_translation_enabled", Group.ENHANCE,
            "评论AI翻译（实验性）", "位于长按评论菜单中，移植于国内版新特性，可能会存在问题"),
    STORY_ACCURATE_SEEK("bilifix_story_accurate_seek_enabled", Group.ENHANCE,
            "竖屏视频精准跳转", "移除跳转关键帧纠正，跳转可能会变慢"),
    DOMESTIC_FEED("bilifix_domestic_feed_enabled", Group.ENHANCE,
            "使用国内版推荐", "尝试从国内版拉取首页推荐，意义不明"),
    VERBOSE_LOGGING("bilifix_verbose_logging_enabled", Group.DEBUG,
            "详细日志", "输出调试日志，会影响性能，反馈问题时务必开启，重启应用后生效"),
    STARTUP_UPDATE_CHECK("bilifix_startup_update_check_enabled", Group.ABOUT,
            "启动时检查更新", "更快的获取模块更新信息，体验新增功能与修复，默认关闭");

    public enum Group {
        REPAIR("修复"),
        ENHANCE("增强"),
        DEBUG("调试"),
        ABOUT("关于");

        public final String title;

        Group(String title) {
            this.title = title;
        }
    }

    /** The name in the settings file and in the broadcast between processes; never change it. */
    public final String key;
    public final Group group;
    public final String title;
    public final String summary;

    Setting(String key, Group group, String title, String summary) {
        this.key = key;
        this.group = group;
        this.title = title;
        this.summary = summary;
    }
}
