#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// 方案 B 按键方案中转同步（P2P 经被控端本地持久化中转）与悬浮自定义按键本地存储封装。
/// 底层复用共享 C++ `crossdesk::keymap_sync` 模块，保证 JSON 结构、默认值、时间戳合并与安卓完全一致。
@interface CrossDeskKeymapVault : NSObject

/// 本机悬浮自定义按键 JSON（与安卓 SharedPreferences("floating_keymap_v1") 的 "state" 字段格式 1:1 兼容）。
+ (NSString *)localFloatingKeymapJSON NS_SWIFT_NAME(localFloatingKeymapJSON());

/// 保存本机悬浮自定义按键 JSON（自动经 C++ 模块校验、规范化与限制裁剪）。
+ (BOOL)setLocalFloatingKeymapJSON:(NSString *)json NS_SWIFT_NAME(setLocalFloatingKeymapJSON(_:));

/// 将安卓/同步得来的 profileId 设为当前激活悬浮按键方案（找不到则忽略）。
+ (BOOL)selectFloatingProfile:(NSString *)profileId;

/// 构造 `keymap_vault` get 请求 JSON，返回请求 ID 供回包关联校验。
- (nullable NSString *)buildGetRequestJSONWithRequestId:(uint32_t * _Nonnull)requestId
    NS_SWIFT_NAME(buildGetRequest(requestId:));

/// 构造 `keymap_vault` put 请求 JSON（打包本地悬浮按键 + 键盘映射字符串）。
/// 非 nil 的键盘字符串（含空串）会显式写入对应平台字段；hasKeyboardWindows/hasKeyboardMacos 控制字段存在性。
- (nullable NSString *)buildPutRequestJSONWithKeyboardWindows:(nullable NSString *)keyboardWindows
                                         keyboardMacos:(nullable NSString *)keyboardMacos
                                            requestId:(uint32_t * _Nonnull)requestId
    NS_SWIFT_NAME(buildPutRequest(keyboardWindows:keyboardMacos:requestId:));

/// 解析被控端发来的 `keymap_vault` reply JSON（纯解析，不修改本地存储）。
/// 返回 dictionary（`requestId`, `ok`, `floatingJSON`, `hasKeyboardWindows`, `keyboardWindows`, `hasKeyboardMacos`, `keyboardMacos`, `updatedAt`, `error`），非本协议返回 nil。
+ (nullable NSDictionary<NSString *, id> *)parseIncomingReplyJSON:(NSString *)json NS_SWIFT_NAME(parseIncomingReplyJSON(_:));

@end

NS_ASSUME_NONNULL_END
