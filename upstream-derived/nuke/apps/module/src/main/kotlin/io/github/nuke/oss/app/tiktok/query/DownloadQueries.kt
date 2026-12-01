package io.github.nuke.oss.app.tiktok.query

import io.github.nuke.oss.app.shared.dex.DexQueries
import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.field
import io.github.nuke.oss.app.shared.dex.method
import io.github.nuke.oss.app.shared.dex.uniqueClass
import io.github.nuke.oss.app.shared.dex.uniqueField
import io.github.nuke.oss.app.shared.dex.uniqueMethod
import java.lang.reflect.Modifier
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.UsingType
import org.luckypray.dexkit.query.matchers.MethodMatcher

// Dex queries for downloading and saving media (videos, image sets, comment media), located the same way as
// FeedQueries.
@DexQueries
internal object DownloadQueries {
    private const val AWEME = "com.ss.android.ugc.aweme.feed.model.Aweme"
    private const val VIDEO = "com.ss.android.ugc.aweme.feed.model.Video"
    private const val SERIALIZED = "com.google.gson.annotations.SerializedName"
    private const val SAVE_ITEM = "com.ss.android.ugc.aweme.comment.manager.longclickaction.actions.SaveImageActionItem"
    private const val COMMENT = "com.ss.android.ugc.aweme.comment.model.Comment"
    private const val COMMENT_IMAGE = "com.ss.android.ugc.aweme.comment.model.CommentImageStruct"
    private const val PRIVACY = "com.ss.android.ugc.aweme.feed.share.video.SharePrivacyVideoApi\$PrivacyVideoResponse"
    private const val AB_TEST = "com.ss.android.ugc.aweme.services.external.IABTestService"
    private const val STORY = "com.ss.android.ugc.aweme.services.external.ui.IStoryService"
    private const val PRESS_PANEL = "com.ss.android.ugc.aweme.feed.long_press_panel.impl.LongPressPanelFragmentImpl"
    private const val PRESS_PARAMS = "com.ss.android.ugc.aweme.feed.long_press_panel.model.LongPressPanelParams"

    // The video's playable address: the no-argument getter of the address model that reads both play_addr and
    // play_addr_265 but not the ratio field.
    val VIDEO_PLAY = DexQuery { bridge ->
        val candidates = bridge.findMethod {
            matcher {
                declaredClass = VIDEO
                paramCount = 0
                returnType = "com.ss.android.ugc.aweme.feed.model.VideoUrlModel"
                usingFields {
                    listOf("play_addr", "play_addr_265").forEach { key ->
                        add { field { annotations { add { type = SERIALIZED; usingEqStrings(key) } } } }
                    }
                }
            }
        }.filter { data ->
            data.usingFields.none { usage ->
                usage.field.annotations.any { annotation ->
                    annotation.typeName == SERIALIZED && annotation.elements.any { it.value.stringValue() == "ratio" }
                }
            }
        }
        check(candidates.size == 1) { "expected one method, found ${candidates.size}" }
        candidates.single().descriptor
    }

    private fun videoField(serialized: String) = field {
        matcher { declaredClass = VIDEO; annotations { add { type = SERIALIZED; usingEqStrings(serialized) } } }
    }

    val VIDEO_DOWNLOAD = videoField("download_addr")
    // The three playable addresses a download can be taken from, read straight from their serialized fields.
    val VIDEO_PLAY_ADDR = videoField("play_addr")
    val VIDEO_PLAY_H264 = videoField("play_addr_h264")
    val VIDEO_PLAY_H265 = videoField("play_addr_265")
    val VIDEO_WATERMARK = videoField("has_watermark")
    val VIDEO_SUFFIX_WATERMARK = videoField("has_download_suffix_logo_addr")

    // The place the download address of a video is chosen.
    val VIDEO_ADDRESS = method {
        matcher {
            returnType = "com.ss.android.ugc.aweme.feed.model.VideoUrlModel"
            paramTypes(AWEME)
            invokeMethods {
                add { descriptor = "Lcom/google/gson/Gson;-><init>()V" }
                add { descriptor = "Lcom/ss/android/ugc/aweme/feed/model/Aweme;->getVideo()Lcom/ss/android/ugc/aweme/feed/model/Video;" }
            }
        }
    }

    private fun DexKitBridge.imageDownloadOwner() = findMethod {
        matcher { returnType = "void"; paramTypes("com.ss.android.ugc.aweme.sharer.ui.SharePackage"); usingEqStrings("downloadImage") }
    }.also { check(it.size == 1) { "expected one image download method, found ${it.size}" } }.single()

    val IMAGE_DOWNLOAD = DexQuery { bridge -> bridge.imageDownloadOwner().descriptor }

    // The Aweme the image download step works on.
    val DOWNLOAD_AWEME = DexQuery { bridge ->
        val owner = bridge.imageDownloadOwner().declaredClassName
        bridge.uniqueField { matcher { declaredClass = owner; type = AWEME } }
    }

    val IMAGE_EXECUTOR = method {
        matcher { returnType = "boolean"; paramCount = 1; usingEqStrings("/douyin", "share_", ".png", "DownLoadExecutor") }
    }

    val LIVE_EXECUTOR = method {
        matcher { returnType = "boolean"; paramCount = 1; usingEqStrings("DownloadLiveExecutor", "encode live photo isFinish: ") }
    }

    val TASK_PATHS = method {
        matcher {
            declaredClass = "com.ss.android.ugc.aweme.share.business.camera.publish.infer.AbsTask"
            returnType = "java.util.List"
            paramCount = 0
        }
    }

    // The long-press menu's "save" item: its click takes the View that was tapped, and the post it acts on is the one
    // the panel module holds. Both belong to classes the host keeps unobfuscated.
    val PANEL_DOWNLOAD_CLICK = method {
        matcher {
            declaredClass = "com.ss.android.ugc.aweme.feed.long_press_panel.modules.business.homepage.LppDownloadModule"
            paramTypes("android.view.View")
            returnType = "void"
        }
    }

    val PANEL_AWEME = method {
        matcher {
            declaredClass = "com.ss.android.ugc.aweme.feed.long_press_panel.modules.LongPressPanelAbsModule"
            paramCount = 0
            returnType = AWEME
        }
    }

    val PRESS_PANEL_VIEW = method {
        matcher {
            declaredClass = PRESS_PANEL
            name = "onViewCreated"
            paramTypes("android.view.View", "android.os.Bundle")
            returnType = "void"
        }
    }

    val PRESS_PANEL_PARAMS = field { matcher { declaredClass = PRESS_PANEL; type = PRESS_PARAMS } }
    val PRESS_PARAMS_AWEME = field { matcher { declaredClass = PRESS_PARAMS; type = AWEME } }

    val LOCAL_MASK = method {
        matcher { returnType = "boolean"; paramCount = 0; usingEqStrings("save_image_to_video_local_water_mask_enable") }
    }

    // The live photo mask switch: the implementation, in the class that also reads the local mask switch, of the
    // interface method the live photo exporter calls.
    val LIVE_MASK = DexQuery { bridge ->
        val api = bridge.findMethod {
            matcher {
                declaredClass = AB_TEST
                returnType = "boolean"
                paramCount = 0
                callerMethods { add { usingEqStrings("_with_watermark.mp4") } }
            }
        }.also { check(it.size == 1) { "expected one interface method, found ${it.size}" } }.single()
        val implementation = bridge.findClass {
            matcher {
                interfaces { add { className = AB_TEST } }
                usingEqStrings("save_image_to_video_local_water_mask_enable")
            }
        }.also { check(it.size == 1) { "expected one implementation, found ${it.size}" } }.single()
        bridge.uniqueMethod {
            matcher { declaredClass = implementation.name; name = api.name; returnType = "boolean"; paramCount = 0 }
        }
    }

    val STORY_SINGLE = method {
        matcher {
            returnType = "void"
            usingEqStrings("asve")
            declaredClass { interfaces { add { className = STORY } } }
        }
    }

    val STORY_MULTI = method {
        matcher {
            returnType = "void"
            paramTypes(
                "android.app.Activity", "androidx.lifecycle.LifecycleOwner", "java.util.List",
                "com.ss.android.ugc.aweme.music.model.Music", "boolean", "boolean", "java.lang.String", "boolean",
                "kotlin.jvm.functions.Function1",
            )
            declaredClass { interfaces { add { className = STORY } }; usingEqStrings("asve") }
            invokeMethods { add { name = "<init>"; declaredClass { usingEqStrings("feed_save_local_images_use_slides") } } }
        }
    }

    // A public final method of an abstract class with one parameter that reads the NORMAL, GRAYED and HIDDEN states.
    private fun permission(matcher: MethodMatcher) = matcher.apply {
        modifiers = Modifier.PUBLIC or Modifier.FINAL
        declaredClass { modifiers = Modifier.ABSTRACT }
        paramCount = 1
        usingFields {
            listOf("NORMAL", "GRAYED", "HIDDEN").forEach { symbol ->
                add { field { name = symbol; type { superClass = "java.lang.Enum"; usingEqStrings("NORMAL", "GRAYED", "HIDDEN") } } }
            }
        }
    }

    private fun DexKitBridge.permissionMethod() = findMethod { matcher { permission(this) } }
        .also { check(it.size == 1) { "expected one permission method, found ${it.size}" } }.single()

    val PERMISSION = DexQuery { bridge -> bridge.permissionMethod().descriptor }

    // The status enum field of the permission result.
    val PERMISSION_STATUS = DexQuery { bridge ->
        val method = bridge.permissionMethod()
        bridge.uniqueField {
            matcher {
                declaredClass = method.returnTypeName
                type { superClass = "java.lang.Enum"; usingEqStrings("NORMAL", "GRAYED", "HIDDEN") }
            }
        }
    }

    // Which action the permission checker belongs to (DOWNLOAD, DUET and so on).
    val CHECKER_KIND = DexQuery { bridge ->
        val owner = bridge.permissionMethod().declaredClassName
        bridge.uniqueMethod {
            matcher { declaredClass = owner; paramCount = 0; returnType { superClass = "java.lang.Enum"; usingEqStrings("DOWNLOAD", "DUET") } }
        }
    }

    val GALLERY_DOWNLOAD = method {
        matcher {
            returnType = "void"
            paramTypes(AWEME, "java.lang.String")
            invokeMethods { listOf("getVideo", "isAwemeFromXiGua", "getDownloadStatus", "getAid").forEach { n -> add { declaredClass = AWEME; name = n } } }
        }
    }

    // The int field Aweme.getDownloadStatus reads; its name is obfuscated.
    val AWEME_DOWNLOAD_STATUS = field {
        matcher {
            declaredClass = "com.ss.android.ugc.aweme.feed.model.AwemeStatus"
            type = "int"
            readMethods { add { declaredClass = AWEME; name = "getDownloadStatus"; returnType = "int"; paramCount = 0 } }
        }
    }

    val PRIVACY_DOWNLOAD = method {
        matcher {
            returnType = "io.reactivex.Observable"
            paramTypes("java.lang.String")
            modifiers = Modifier.PUBLIC or Modifier.STATIC or Modifier.FINAL
            declaredClass { usingEqStrings("https://www.snssdk.com") }
        }
    }

    val PRIVACY_STATUS = field {
        matcher { declaredClass = PRIVACY; annotations { add { type = SERIALIZED; usingEqStrings("status") } } }
    }

    val PRIVACY_MESSAGE = field {
        matcher { declaredClass = PRIVACY; annotations { add { type = SERIALIZED; usingEqStrings("msg") } } }
    }

    // Comment media.
    val COMMENT_IMAGE_DOWNLOAD = method {
        matcher {
            declaredClass = COMMENT_IMAGE
            paramCount = 0
            returnType = "com.ss.android.ugc.aweme.base.model.UrlModel"
            usingFields { add { field { annotations { add { type = SERIALIZED; usingEqStrings("download_url") } } } } }
        }
    }

    val COMMENT_IMAGE_ORIGIN = field {
        matcher { declaredClass = COMMENT_IMAGE; annotations { add { type = SERIALIZED; usingEqStrings("origin_url") } } }
    }

    val COMMENT_AUDIO_CONTENT = field {
        matcher {
            declaredClass = "com.ss.android.ugc.aweme.comment.model.CommentAudioStruct"
            annotations { add { type = SERIALIZED; usingEqStrings("content") } }
        }
    }

    val SAVE_VISIBLE = method {
        matcher { declaredClass = SAVE_ITEM; returnType = "boolean"; paramCount = 0 }
    }

    val SAVE_CLICK = method {
        matcher { declaredClass = SAVE_ITEM; returnType = "void"; paramTypes("int"); usingEqStrings("bpea-comment_save_image_to_album") }
    }

    private fun DexKitBridge.whiteListMethod() = findMethod {
        matcher { returnType = "java.util.Set"; paramCount = 1; usingEqStrings("custom", "default"); modifiers = Modifier.PUBLIC or Modifier.STATIC }
    }.also { check(it.size == 1) { "expected one white list method, found ${it.size}" } }.single()

    val COMMENT_WHITE_LIST = DexQuery { bridge -> bridge.whiteListMethod().descriptor }

    // The field of the save action item that holds the menu parameters.
    val SAVE_PARAMS = DexQuery { bridge ->
        val params = bridge.whiteListMethod().paramTypes.single()
        bridge.uniqueField { matcher { declaredClass = SAVE_ITEM; type = params.name } }
    }

    // The field of the menu parameters that holds the comment.
    val PARAMS_COMMENT = DexQuery { bridge ->
        val params = bridge.whiteListMethod().paramTypes.single()
        bridge.uniqueField { matcher { declaredClass = params.name; type = COMMENT } }
    }

    // The "Listen to Douyin" local content filter.
    val LISTEN_FILTER = method {
        matcher { returnType = "boolean"; paramTypes(AWEME, "java.lang.String"); usingEqStrings("listen_video_status") }
    }

    // Story25 (in-today-publish / 24h limited story) native save-to-album unfiltering.
    // The enum declaring long-press / share panel module IDs (obfuscated under R8 on 41.2, e.g. X.0yJA); its single
    // no-arg String method returns each constant's wire key (DOWNLOAD -> "download").
    val LPP_CONFIG_MODULE_ID_GET_ID = DexQuery { bridge ->
        val enumClass = bridge.uniqueClass {
            matcher {
                superClass = "java.lang.Enum"
                usingEqStrings("block_post", "dislike", "download", "2_story")
            }
        }
        bridge.uniqueMethod {
            searchClasses = listOf(enumClass)
            matcher {
                paramCount = 0
                returnType = "java.lang.String"
            }
        }
    }

    // SharePanelFuncConfig's func_config getter (excluding SharePanelFuncConfigDiff, which also carries base_conf).
    val SHARE_PANEL_FUNC_CONFIG = DexQuery { bridge ->
        val candidates = bridge.findField {
            matcher {
                type = "java.util.List"
                annotations { add { type = SERIALIZED; usingEqStrings("func_config") } }
            }
        }.filter { field ->
            field.declaredClass.fields.none { sibling ->
                sibling.annotations.any { annotation ->
                    annotation.typeName == SERIALIZED && annotation.elements.any { it.value.stringValue() == "base_conf" }
                }
            }
        }
        check(candidates.size == 1) { "expected one func_config field, found ${candidates.size}" }
        val field = candidates.single()
        bridge.uniqueMethod {
            searchClasses = listOf(field.declaredClass)
            matcher {
                paramCount = 0
                returnType = "java.util.List"
                usingFields {
                    add {
                        descriptor = field.descriptor
                        usingType = UsingType.Read
                    }
                }
            }
        }
    }

    // SharePanelLine's Parcelable list of SharePanelBtn entries (@SerializedName("line")).
    val SHARE_PANEL_LINE_FIELD = DexQuery { bridge ->
        val candidates = bridge.findField {
            matcher {
                declaredClass { interfaces { add { className = "android.os.Parcelable" } } }
                type = "java.util.List"
                annotations { add { type = SERIALIZED; usingEqStrings("line") } }
            }
        }
        val chosen = candidates.singleOrNull()
            ?: candidates.singleOrNull { it.declaredClassName.endsWith(".SharePanelLine") }
            ?: error("expected one SharePanelLine field, found ${candidates.size}: " + candidates.take(8).joinToString { it.descriptor })
        chosen.descriptor
    }

    // SharePanelBtn's Parcelable key field (@SerializedName("key") beside @SerializedName("light_icon_url")).
    val SHARE_PANEL_BTN_KEY_FIELD = field {
        matcher {
            declaredClass {
                interfaces { add { className = "android.os.Parcelable" } }
                fields { add { annotations { add { type = SERIALIZED; usingEqStrings("light_icon_url") } } } }
            }
            type = "java.lang.String"
            annotations { add { type = SERIALIZED; usingEqStrings("key") } }
        }
    }

    private fun storyPanelListGetter(serialized: String) = DexQuery { bridge ->
        val candidates = bridge.findField {
            matcher {
                type = "java.util.List"
                annotations { add { type = SERIALIZED; usingEqStrings(serialized) } }
            }
        }
        check(candidates.size == 1) { "expected one $serialized field, found ${candidates.size}" }
        val field = candidates.single()
        bridge.uniqueMethod {
            searchClasses = listOf(field.declaredClass)
            matcher {
                paramCount = 0
                returnType = "java.util.List"
                usingFields {
                    add {
                        descriptor = field.descriptor
                        usingType = UsingType.Read
                    }
                }
            }
        }
    }

    val STORY25_OTHER_WHITE_LIST = storyPanelListGetter("other_function_white_list")
    val STORY25_SELF_WHITE_LIST = storyPanelListGetter("self_function_white_list")
    val STORY25_SELF_OUT_OF_TTL_BLACK_LIST = storyPanelListGetter("self_out_of_ttl_function_black_list")
}
