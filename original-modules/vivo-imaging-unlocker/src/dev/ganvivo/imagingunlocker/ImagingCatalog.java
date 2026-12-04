package dev.ganvivo.imagingunlocker;

/**
 * 面向普通用户的影像能力清单与实机核实入口目录（去调试化文案）。
 */
final class ImagingCatalog {

    static final int SCOPE_CAMERA = 0;
    static final int SCOPE_GALLERY = 1;

    static final class FeatureGroup {
        final int scope;
        final String settingKey;
        final String title;
        final String subtitle;
        final String badgeText;
        final int iconType;
        final int accentColor;
        final int accentBg;
        final String[] tags;
        final String entryHint;
        final String[] highlights;

        FeatureGroup(int scope, String settingKey, String title, String subtitle,
                String badgeText, int iconType, int accentColor, int accentBg,
                String[] tags, String entryHint, String[] highlights) {
            this.scope = scope;
            this.settingKey = settingKey;
            this.title = title;
            this.subtitle = subtitle;
            this.badgeText = badgeText;
            this.iconType = iconType;
            this.accentColor = accentColor;
            this.accentBg = accentBg;
            this.tags = tags;
            this.entryHint = entryHint;
            this.highlights = highlights;
        }
    }

    static final class EntryItem {
        final int scope;
        final String title;
        final String path;
        final String note;
        final String requirement;

        EntryItem(int scope, String title, String path, String note, String requirement) {
            this.scope = scope;
            this.title = title;
            this.path = path;
            this.note = note;
            this.requirement = requirement;
        }
    }

    static final FeatureGroup[] CAMERA_GROUPS = new FeatureGroup[] {
            new FeatureGroup(
                    SCOPE_CAMERA,
                    FeatureSwitches.KEY_CAM_WATERMARK,
                    "全系限定与联名水印",
                    "补齐 17 款本机内置限定、联名与跨系列水印",
                    null,
                    UiKit.ICON_WATERMARK,
                    UiKit.ACCENT_CORAL,
                    UiKit.ACCENT_CORAL_BG,
                    new String[] { "迪士尼 2026", "罗小黑", "周杰伦《晴天》", "4K Live", "iQOO / S 柔光环" },
                    "原厂相机 › 右上角设置 › 水印",
                    new String[] {
                            "2026 迪士尼五大联名、2025 迪士尼与疯狂动物城限定边框",
                            "罗小黑、周杰伦《晴天》、4K 动态照片水印与落日/胶片水印",
                            "iQOO 定制 4 款、S 系列柔光环 3 款与旅拍限定样式"
                    }
            ),
            new FeatureGroup(
                    SCOPE_CAMERA,
                    FeatureSwitches.KEY_CAM_HUMANITIES,
                    "大师影调与电影风格",
                    "解锁后置光影人像、专业模式富士 NC 与录像胶片多风格",
                    null,
                    UiKit.ICON_STREET,
                    UiKit.ACCENT_INDIGO,
                    UiKit.ACCENT_INDIGO_BG,
                    new String[] { "光影人像", "富士 NC", "电影 LUT", "视频胶片" },
                    "人像 / 专业 / 录像 › 顶部影调与电影风格栏",
                    new String[] {
                            "人像补齐「光影人像」，风光保留原厂 V4 与 Remosaic 影调分支",
                            "专业模式支持富士 NC 与大师影调，CCVB LUT 升级 v3、电影人像 LUT 升级 v7",
                            "录像开放 ARRI 胶片色彩与多风格影调，支持人像 EIS 与风光/快摄 ISO 扩展"
                    }
            ),
            new FeatureGroup(
                    SCOPE_CAMERA,
                    FeatureSwitches.KEY_CAM_PRO_VIDEO,
                    "专业视频 LOG 与杜比高帧",
                    "发挥主摄传感器硬件能力，解锁 LOG、DCG HDR 与 8K",
                    null,
                    UiKit.ICON_CINEMA,
                    UiKit.ACCENT_AMBER,
                    UiKit.ACCENT_AMBER_BG,
                    new String[] { "专业视频 LOG", "DCG HDR", "4K120 杜比", "主摄 8K", "三摄切镜" },
                    "录像 / 专业模式 › 顶部 LOG、HDR、分辨率与 RAW 选项",
                    new String[] {
                            "专业模式 V4 与专业视频 LOG V2，支持 HDR 下 LUT 实时监看与三摄无缝切换",
                            "开启硬件级 DCG HDR、4K 120 帧杜比视界/LOG 与主摄 8K 录像",
                            "支持 4K60 录像切镜、延时 4K 变焦、RAW 保存、视频虚化美颜同开与空间降噪"
                    }
            ),
            new FeatureGroup(
                    SCOPE_CAMERA,
                    FeatureSwitches.KEY_CAM_PHOTO_AI,
                    "星空人像与艺术月亮",
                    "解锁艺术月亮、星空人像与抓拍 V9（保留原厂风光 V5）",
                    null,
                    UiKit.ICON_MOUNTAIN,
                    UiKit.ACCENT_EMERALD,
                    UiKit.ACCENT_EMERALD_BG,
                    new String[] { "星空人像", "艺术月亮", "烟花人像", "32MP 前置", "抓拍 V9" },
                    "风光 / 夜景 / 拍照 › 顶部功能栏与焦段环",
                    new String[] {
                            "开启艺术月亮、星空人像与烟花人像智能识别（风光保留原厂 V5 Pro/RAW/三脚架）",
                            "开放动态对焦标尺与全模式等效焦距；动态照片保持原厂行为，模块不做任何改动",
                            "前置人像开放 32MP 高像素、圆环变焦与夜景推荐，支持长焦画中画与抓拍 V9"
                    }
            ),
            new FeatureGroup(
                    SCOPE_CAMERA,
                    FeatureSwitches.KEY_CAM_EXPERIMENTAL,
                    "25MP 高解析融合输出",
                    "拍照与风光模式开放 2500 万像素高解析融合档位",
                    "扩展项",
                    UiKit.ICON_SPATIAL,
                    UiKit.ACCENT_TEAL,
                    UiKit.ACCENT_TEAL_BG,
                    new String[] { "25MP 融合", "高解析拍照" },
                    "拍照 / 风光 › 顶部分辨率切换",
                    new String[] {
                            "拍照与风光模式新增 2500 万像素高解析融合档位",
                            "Fold 版原厂相机 APK 未编入空间相机组件，已严格排除以免异常",
                            "作为独立扩展开关，如遇场景不需要可随时单独关闭"
                    }
            ),
            new FeatureGroup(
                    SCOPE_CAMERA,
                    FeatureSwitches.KEY_CAM_LIVE_LOCK,
                    "动态照片锁定常开",
                    "互斥功能退出后自动恢复动态照片，不再被持久化关闭",
                    "增强项",
                    UiKit.ICON_CAMERA_MINI,
                    UiKit.ACCENT_ROSE,
                    UiKit.ACCENT_ROSE_BG,
                    new String[] { "能开就开", "自动恢复" },
                    "原厂相机 › 动态照片按钮（保持原厂行为，不改规格）",
                    new String[] {
                            "风格/滤镜、HDR、微距、高像素、运动抓拍、顶栏 AI 视觉等互斥功能退出后，动态照片自动恢复为开",
                            "系统与互斥规则触发的关闭只当次生效、不再写入持久化；你手动点关仍当次有效，重开相机后恢复常开",
                            "仅在原厂动态照片按钮可见可点的状态下恢复；不需要时可在此单独关闭"
                    }
            )
    };

    static final FeatureGroup[] GALLERY_GROUPS = new FeatureGroup[] {
            new FeatureGroup(
                    SCOPE_GALLERY,
                    FeatureSwitches.KEY_GAL_SWITCHES,
                    "相册大师影调与高阶修图",
                    "精准放行 28 项正向编辑、影调、空间视效与杜比能力",
                    "28 项",
                    UiKit.ICON_SPARKLES,
                    UiKit.ACCENT_VIOLET,
                    UiKit.ACCENT_VIOLET_BG,
                    new String[] { "全量大师影调", "《晴天》影调/音乐", "空间视效 3D/4D", "杜比与 LOG 监看", "AI 构图与风格" },
                    "单图 › 编辑 › 滤镜 / AI 修复 / 人像 / 贴纸；预览页空间视效；相册设置 LOG 监看",
                    new String[] {
                            "滤镜影调解锁大师日光、大师夜景、理光正负片、富士 CC/NC、人文银盐与《晴天》",
                            "编辑增强包含 AI 构图、AI 风格、定制美颜、一键换妆、去摩尔纹、炫光减弱与证照隐私打码",
                            "创意与视听包含空间视效 3D/4D、动态贴纸描边、Live 涂鸦、拼图《晴天》音乐、杜比编辑、LOG 监看与 200MP 原画质保存"
                    }
            ),
            new FeatureGroup(
                    SCOPE_GALLERY,
                    FeatureSwitches.KEY_GAL_WATERMARKS,
                    "相册 7.0 全系限定水印",
                    "解除机型与过期时间限制，自动合入跨系列内置模板",
                    "全系列",
                    UiKit.ICON_STAMP,
                    UiKit.ACCENT_ROSE,
                    UiKit.ACCENT_ROSE_BG,
                    new String[] { "蔡司蓝标内嵌", "迪士尼 2026 五款", "罗小黑", "《晴天》边框", "旅拍 / iQOO" },
                    "单图 › 编辑 › 水印 / 边框（品牌栏 · 联名栏 · 旅拍栏）",
                    new String[] {
                            "品牌栏解锁蔡司蓝标内嵌、4K 动态照片、S60 CMF 与 iQOO 参数边框",
                            "联名栏解除时间限制，常驻 2026 迪士尼五款、2025 迪士尼/疯狂动物城、罗小黑与周杰伦《晴天》",
                            "旅拍栏补齐马来西亚 2026、Wonderful Indonesia 等本机内置资产"
                    }
            )
    };

    static final EntryItem[] GALLERY_ENTRIES = new EntryItem[] {
            new EntryItem(
                    SCOPE_GALLERY,
                    "全量大师影调与《晴天》影调",
                    "单图 › 编辑 › 滤镜 / 影调",
                    "含大师日光、大师夜景、理光正片/负片、冷白、富士 CC/NC、人文银盐与周杰伦《晴天》",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "7.0 全系限定与跨系列水印",
                    "单图 › 编辑 › 水印 / 边框",
                    "品牌栏含蔡司蓝标内嵌、4K Live、CMF、iQOO 参数；联名栏含 2026/2025 迪士尼、罗小黑、《晴天》；旅拍栏含马来西亚与印尼",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "空间视效 3D / 4D",
                    "单图预览页 › 空间视效",
                    "将普通高清照片转为裸眼景深立体视效，支持 3D 与 4D 交互动态",
                    "分辨率 ≥ 900×1920 · 比例 0.4~2.5 · 非视频/截屏/DNG/全景"
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "AI 构图",
                    "单图 › 编辑 › 裁剪 / AI 修图",
                    "智能分析画面主体并给出多组二次构图裁切建议",
                    "图片需 ≥ 1000 万像素 · 宽高比 1:3~3:1"
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "AI 风格",
                    "单图 › 上滑推荐卡片 / 编辑",
                    "单图预览上滑卡片或编辑栏中直接触发 AI 风格化重绘",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "定制美颜与一键换妆",
                    "人像照 › 编辑 › 人像美颜",
                    "支持参考图妆容迁移与专属定制美颜方案",
                    "需检测到清晰正脸（人脸框 > 75px · 侧脸角 ≤ 50°）"
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "去摩尔纹与炫光减弱",
                    "单图 › 编辑 › AI 修复 / 消除",
                    "翻拍屏幕条纹用去摩尔纹；强逆光鬼影与光斑用炫光减弱",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "证照隐私保护",
                    "证件照预览提示 / 编辑 › 马赛克",
                    "浏览身份证、银行卡等敏感证件照时自动提供一键隐私打码",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "动态贴纸、描边与 Live 涂鸦",
                    "单图 / 动态照片 › 编辑 › 贴纸 / 涂鸦",
                    "静态图支持动态贴纸与自定义描边；动态照片可直接叠加涂鸦与文字",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "拼图《晴天》联名音乐",
                    "多选照片 › 创作 › 拼图 › 配乐",
                    "拼图配乐列表内新增周杰伦《晴天》联名配乐",
                    null
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "动态照片音频降噪与编辑",
                    "动态照片 › 编辑",
                    "支持动态照片人声/环境音频降噪及运动多风格 2 秒动图播放",
                    "音频降噪仅对包含音轨的动态照片显示"
            ),
            new EntryItem(
                    SCOPE_GALLERY,
                    "LOG 监看、杜比编辑、舞台降噪与原画质",
                    "相册右上角「⋮」› 设置 / 视频播放页",
                    "支持 LOG 还原监看、杜比视界渲染剪辑、舞台原声降噪、200MP 原画质保存与外设手柄翻页",
                    "舞台原声降噪仅对相机舞台模式视频生效"
            )
    };

    static final EntryItem[] CAMERA_ENTRIES = new EntryItem[] {
            new EntryItem(
                    SCOPE_CAMERA,
                    "全系限定、联名与落日/胶片水印",
                    "相机右上角设置 › 水印",
                    "在原厂水印基础上直接新增 17 款联名、iQOO 定制与 S 系列柔光环水印",
                    null
            ),
            new EntryItem(
                    SCOPE_CAMERA,
                    "光影人像、专业富士 NC 与电影 LUT",
                    "人像 / 专业 / 录像 › 顶部影调与风格",
                    "人像补齐「光影人像」，专业模式补齐富士 NC 与大师影调，录像补齐 ARRI 胶片与多风格",
                    null
            ),
            new EntryItem(
                    SCOPE_CAMERA,
                    "专业视频 LOG、DCG HDR 与主摄 8K",
                    "录像 / 专业视频 › 顶部 LOG / HDR / 分辨率",
                    "开放 LOG V2、HDR 下 LUT 监看、三摄切镜、4K120 杜比/LOG、RAW 保存与主摄 8K",
                    "8K 录像仅限后置主摄，前置录像受传感器限制维持 1080P"
            ),
            new EntryItem(
                    SCOPE_CAMERA,
                    "艺术月亮、星空人像与烟花人像",
                    "风光 / 夜景 / 拍照 › 顶部功能栏",
                    "包含星空人像、艺术月亮、烟花人像、前置 32MP 人像及抓拍 V9（保留风光 V5 原厂 Pro/RAW）；动态照片保持原厂行为",
                    null
            ),
            new EntryItem(
                    SCOPE_CAMERA,
                    "25MP 高解析融合",
                    "拍照 / 风光 › 顶部分辨率",
                    "由独立扩展开关控制，随时可单独关闭而不影响其他功能",
                    null
            ),
            new EntryItem(
                    SCOPE_CAMERA,
                    "动态照片锁定常开",
                    "原厂相机 › 动态照片按钮",
                    "互斥功能退出后自动恢复为开；系统与互斥规则的关闭只当次生效，手动点关仍当次有效",
                    "风格/滤镜、HDR、微距、高像素、运动抓拍、顶栏 AI 视觉等互斥期间保持关闭，属原厂规则"
            )
    };

    private ImagingCatalog() {
    }

    static FeatureGroup[] allGroups() {
        FeatureGroup[] all = new FeatureGroup[CAMERA_GROUPS.length + GALLERY_GROUPS.length];
        System.arraycopy(CAMERA_GROUPS, 0, all, 0, CAMERA_GROUPS.length);
        System.arraycopy(GALLERY_GROUPS, 0, all, CAMERA_GROUPS.length, GALLERY_GROUPS.length);
        return all;
    }
}
